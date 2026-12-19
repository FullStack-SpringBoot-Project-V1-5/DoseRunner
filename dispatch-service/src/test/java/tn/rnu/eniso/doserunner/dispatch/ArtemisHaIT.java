package tn.rnu.eniso.doserunner.dispatch;

import jakarta.jms.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.utility.MountableFile;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;

import static org.assertj.core.api.Assertions.*;
import static tn.rnu.eniso.doserunner.dispatch.ArtemisBrokerIT.management;

class ArtemisHaIT {
    private static GenericContainer<?> broker(Network network, String role) {
        Path configuration = Path.of(System.getProperty("broker.configuration")).getParent();
        return new GenericContainer<>("apache/activemq-artemis:2.44.0")
            .withNetwork(network).withNetworkAliases(role.equals("primary") ? "artemis" : "artemis-backup")
            .withEnv("ARTEMIS_HA_ROLE", role).withEnv("ARTEMIS_CLUSTER_PASSWORD", "c018-isolated-cluster-secret")
            .withEnv("ARTEMIS_USER", "c018").withEnv("ARTEMIS_PASSWORD", "c018-test")
            .withEnv("ANONYMOUS_LOGIN", "false").withExposedPorts(61616)
            .withCopyFileToContainer(MountableFile.forHostPath(configuration), "/opt/doserunner")
            .withCreateContainerCmdModifier(c -> c.withEntrypoint("/bin/bash", "/opt/doserunner/start-ha-broker.sh"))
            .withCommand("run")
            .waitingFor(Wait.forSuccessfulCommand("/bin/bash /opt/doserunner/health-ha.sh"))
            .withStartupTimeout(Duration.ofSeconds(120));
    }

    @Test
    void synchronizedPairPreservesAvroPoliciesAndPersistentScheduledMessagesAcrossColdRestart() throws Exception {
        try (Network network = Network.newNetwork();
             var primary = broker(network, "primary"); var backup = broker(network, "backup")) {
            primary.start(); backup.start();
            String base = Files.readString(Path.of(System.getProperty("broker.configuration")));
            for (var broker : List.of(primary, backup)) {
                String loaded = broker.copyFileFromContainer("/var/lib/artemis-instance/etc/broker.xml",
                    input -> new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                assertThat(loaded.substring(0, loaded.indexOf("<cluster-user>")).stripTrailing())
                    .as("all canonical policies and bindings preserved on each node")
                    .isEqualTo(base.substring(0, base.indexOf("</core>")).stripTrailing());
            }
            verifyContainerClient(network);
            String url = "tcp://" + primary.getHost() + ":" + primary.getMappedPort(61616)
                + "?ha=true&reconnectAttempts=-1&initialConnectAttempts=0&callTimeout=2000&consumerWindowSize=0";
            var codec = AvroMessageCodec.forContracts();
            var messages = new AvroJmsMessages(codec);
            String order = UUID.randomUUID().toString();
            var command = new MissionCommand(UUID.randomUUID().toString(), "HA-PROBE", order, 1,
                List.of(new GridPoint(1, 0)), "C1", Instant.ofEpochMilli(System.currentTimeMillis()));
            // Use the frozen event builder so schema changes cannot silently turn this into a text-message test.
            var timeout = DispatchTimedOut.newBuilder().setEventId(UUID.randomUUID().toString())
                .setOrderId(order).setOccurredAt(Instant.ofEpochMilli(System.currentTimeMillis())).build();
            long deadline = System.currentTimeMillis() + 20000;
            try (var factory = new ActiveMQConnectionFactory(url);
                 var connection = factory.createConnection("c018", "c018-test")) {
                assertThat(factory.isHA()).isTrue();
                assertThat(factory.getReconnectAttempts()).isEqualTo(-1);
                assertThat(factory.getInitialConnectAttempts()).isZero();
                connection.start();
                try (var session = connection.createSession(true, Session.SESSION_TRANSACTED);
                     var control = connection.createSession()) {
                    assertThat(management(control, "broker", "active")).isEqualTo(true);
                    assertThat(management(control, "broker", "replicaSync")).isEqualTo(true);
                    for (String queue : new String[]{"order-service", "dispatch-service", "custody-service",
                            "robot.commands", "dispatch-service.telemetry", "DLQ", "ExpiryQueue"}) {
                        assertThat(management(control, "queue." + queue, "durable")).isEqualTo(true);
                    }
                    assertThat(management(control, "queue.dispatch-service", "filter"))
                        .isEqualTo("eventType IN ('OrderValidated', 'DispatchDecision', 'MissionAborted', 'DeliveryConfirmed')");
                    for (String address : new String[]{"doserunner.events", "robot.commands", "robot.telemetry"}) {
                        ArtemisBrokerIT.assertRetrySettings(management(control, "broker", "getAddressSettingsAsJSON", address).toString());
                    }
                    try (var producer = session.createProducer(session.createQueue(Addresses.ROBOT_COMMANDS))) {
                        var message = messages.toMessage(session, command);
                        message.setStringProperty("robotId", "HA-PROBE");
                        message.setStringProperty("JMSXGroupID", "HA-PROBE");
                        message.setStringProperty("orderId", order);
                        message.setStringProperty("traceId", "c018-trace");
                        producer.send(message, DeliveryMode.PERSISTENT, 4, 0);
                        session.commit();
                    }
                    try (var producer = session.createProducer(session.createTopic(Addresses.EVENTS))) {
                        var message = messages.toMessage(session, timeout);
                        message.setStringProperty("orderId", order);
                        message.setLongProperty("_AMQ_SCHED_DELIVERY", deadline);
                        producer.send(message, DeliveryMode.PERSISTENT, 4, 0);
                        session.commit();
                    }
                    try (var consumer = control.createConsumer(control.createQueue("doserunner.events::order-service"))) {
                        assertThat(consumer.receive(200)).as("deadline not reached").isNull();
                    }
                }
                System.out.println("C018 client=" + factory.getClass().getPackage().getImplementationVersion()
                    + " active=true replicaSync=true persistent command and timeout committed");
            }
            // Stop passive first, then active: this is a cold persistence check, not a failover demonstration.
            var docker = primary.getDockerClient();
            docker.stopContainerCmd(backup.getContainerId()).withTimeout(20).exec();
            docker.stopContainerCmd(primary.getContainerId()).withTimeout(20).exec();
            docker.startContainerCmd(primary.getContainerId()).exec();
            primary.waitingFor(Wait.forSuccessfulCommand("/bin/bash /opt/doserunner/health-ha.sh"));
            awaitHealth(primary);
            docker.startContainerCmd(backup.getContainerId()).exec();
            awaitHealth(backup);
            // Docker can assign a different ephemeral host port when the same container restarts.
            String restartedPort = docker.inspectContainerCmd(primary.getContainerId()).exec().getNetworkSettings()
                .getPorts().getBindings().get(com.github.dockerjava.api.model.ExposedPort.tcp(61616))[0].getHostPortSpec();
            String restartedUrl = "tcp://" + primary.getHost() + ":" + restartedPort
                + "?ha=true&reconnectAttempts=-1&initialConnectAttempts=0&callTimeout=2000&consumerWindowSize=0";
            try (var factory = new ActiveMQConnectionFactory(restartedUrl);
                 var connection = factory.createConnection("c018", "c018-test")) {
                connection.start();
                try (var session = connection.createSession(true, Session.SESSION_TRANSACTED);
                     var commands = session.createConsumer(session.createQueue(Addresses.ROBOT_COMMANDS));
                     var events = session.createConsumer(session.createQueue("doserunner.events::order-service"))) {
                    var raw = (BytesMessage) commands.receive(5000);
                    assertThat(raw).isNotNull();
                    assertThat(raw.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
                    assertThat(raw.getStringProperty("traceId")).isEqualTo("c018-trace");
                    assertThat(raw.getStringProperty("JMSXGroupID")).isEqualTo("HA-PROBE");
                    assertThat(codec.decode(body(raw), MissionCommand.class)).isEqualTo(command);
                    session.rollback();
                    assertThat(commands.receive(5000).getIntProperty("JMSXDeliveryCount")).isEqualTo(2);
                    session.commit();
                    var scheduled = (BytesMessage) events.receive(30000);
                    assertThat(scheduled).isNotNull();
                    assertThat(System.currentTimeMillis()).isGreaterThanOrEqualTo(deadline);
                    assertThat(codec.decode(body(scheduled), DispatchTimedOut.class)).isEqualTo(timeout);
                    session.commit();
                    try (var producer = session.createProducer(session.createQueue(Addresses.ROBOT_COMMANDS));
                         var dlq = session.createConsumer(session.createQueue(Addresses.DLQ))) {
                        producer.send(session.createTextMessage("c018-synthetic-poison")); session.commit();
                        for (int attempt = 1; attempt <= 3; attempt++) {
                            assertThat(commands.receive(8000).getIntProperty("JMSXDeliveryCount")).isEqualTo(attempt);
                            session.rollback();
                        }
                        var dead = (TextMessage) dlq.receive(5000);
                        assertThat(dead).isNotNull();
                        assertThat(dead.getText()).isEqualTo("c018-synthetic-poison");
                        session.commit();
                        assertThat(commands.receive(250)).isNull();
                    }
                    System.out.println("C018 cold restart: retained Avro command, rollback/redelivery and original scheduled deadline verified");
                }
            }
            // Negative authentication uses finite attempts; an HA retry loop must not hang the test.
            try (var factory = new ActiveMQConnectionFactory(restartedUrl.replace("reconnectAttempts=-1", "reconnectAttempts=0"))) {
                assertThatThrownBy(() -> factory.createConnection("c018", "wrong")).isInstanceOf(JMSException.class);
            }
            // Only this disposable primary is killed; the same management URL must reach the promoted backup.
            docker.killContainerCmd(primary.getContainerId()).exec();
            Thread.sleep(3000);
            verifyContainerClient(network);
        }
    }

    private static byte[] body(BytesMessage message) throws JMSException {
        byte[] body = new byte[(int) message.getBodyLength()];
        assertThat(message.readBytes(body)).isEqualTo(body.length);
        return body;
    }

    private static void verifyContainerClient(Network network) throws Exception {
        Path packaged = Path.of(System.getProperty("packaged.application"));
        Path libraries = packaged.getParent().resolve("c018-client-libs");
        Files.createDirectories(libraries);
        try (var jar = new java.util.jar.JarFile(packaged.toFile())) {
            for (var entry : java.util.Collections.list(jar.entries())) {
                if (entry.getName().startsWith("BOOT-INF/lib/") && entry.getName().endsWith(".jar")) {
                    try (var input = jar.getInputStream(entry)) {
                        Files.copy(input, libraries.resolve(Path.of(entry.getName()).getFileName()),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        Path probe = packaged.getParent().resolve("test-classes/tn/rnu/eniso/doserunner/dispatch/HaClientProbe.class");
        Path dlqReader = packaged.getParent().resolve("classes/tn/rnu/eniso/doserunner/dispatch/messaging/DlqManagementReader.class");
        try (var client = new GenericContainer<>("eclipse-temurin:25.0.5_8-jre")
                .withNetwork(network)
                .withCopyFileToContainer(MountableFile.forHostPath(libraries), "/probe/lib")
                .withCopyFileToContainer(MountableFile.forHostPath(probe), "/probe/tn/rnu/eniso/doserunner/dispatch/HaClientProbe.class")
                .withCopyFileToContainer(MountableFile.forHostPath(dlqReader), "/probe/tn/rnu/eniso/doserunner/dispatch/messaging/DlqManagementReader.class")
                .withCommand("java", "-cp", "/probe:/probe/lib/*", HaClientProbe.class.getName())
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(45)))) {
            client.start();
            assertThat(client.getLogs()).contains("C018_NETWORK_CLIENT_OK");
            assertThat(client.getLogs()).contains("C022_HA_DLQ_OK");
            System.out.println(client.getLogs());
        }
    }

    private static void awaitHealth(GenericContainer<?> container) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (System.nanoTime() < until) {
            if (container.execInContainer("/bin/bash", "/opt/doserunner/health-ha.sh").getExitCode() == 0) return;
            Thread.sleep(250);
        }
        fail("HA readiness timed out: " + container.getLogs());
    }
}
