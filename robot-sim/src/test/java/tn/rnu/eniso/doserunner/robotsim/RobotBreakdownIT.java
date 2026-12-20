package tn.rnu.eniso.doserunner.robotsim;

import jakarta.jms.*;
import java.lang.IllegalStateException;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.utility.MountableFile;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.robotsim.messaging.MissionAbortedPublisher;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.contracts.robot.*;
import tn.rnu.eniso.doserunner.robotsim.facade.SimulationFleet;
import tn.rnu.eniso.doserunner.robotsim.pres.MissionCommandListener;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "sim.scheduling-enabled=false")
@DirtiesContext
class RobotBreakdownIT {
    static GenericContainer<?> broker() {
        return new GenericContainer<>("apache/activemq-artemis:2.44.0")
                .withEnv("ARTEMIS_USER", "c020").withEnv("ARTEMIS_PASSWORD", "c020-test")
                .withEnv("ANONYMOUS_LOGIN", "false").withExposedPorts(61616)
                .withCopyFileToContainer(MountableFile.forHostPath(System.getProperty("broker.configuration")),
                        "/var/lib/artemis-instance/etc-override/broker.xml")
                .withCopyFileToContainer(MountableFile.forHostPath(System.getProperty("broker.startup")),
                        "/opt/doserunner/start-broker.sh")
                .withCreateContainerCmdModifier(c -> c.withEntrypoint("/bin/bash", "/opt/doserunner/start-broker.sh"))
                .withCommand("run").waitingFor(Wait.forLogMessage(".*AMQ221007: Server is now active.*", 1))
                .withStartupTimeout(Duration.ofSeconds(90));
    }
    @Container static final GenericContainer<?> BROKER = broker();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.artemis.broker-url", () -> "tcp://" + BROKER.getHost() + ":" + BROKER.getMappedPort(61616)
                + "?callTimeout=2000&reconnectAttempts=0");
        r.add("spring.artemis.user", () -> "c020"); r.add("spring.artemis.password", () -> "c020-test");
    }
    @Autowired ConnectionFactory factory;
    @Autowired AvroJmsMessages messages;
    @Autowired SimulationFleet fleet;
    @MockitoBean LongSupplier simulationClock;
    @MockitoSpyBean MissionCommandListener listener;
    @MockitoSpyBean MissionAbortedPublisher abortPublisher;
    final AtomicLong time = new AtomicLong();

    static void send(Session session, AvroJmsMessages messages, MissionCommand command, String trace) throws Exception {
        var message = messages.toMessage(session, command);
        message.setStringProperty(MessageHeaders.ROBOT_ID, command.getRobotId());
        message.setStringProperty(MessageHeaders.GROUP_ID, command.getRobotId());
        message.setStringProperty(MessageHeaders.ORDER_ID, command.getOrderId());
        message.setStringProperty(MessageHeaders.TRACE_ID, trace);
        message.setJMSCorrelationID(trace + "-correlation");
        try (var producer = session.createProducer(session.createQueue(Addresses.ROBOT_COMMANDS))) {
            producer.send(message, DeliveryMode.PERSISTENT, 4, 0);
        }
    }
    @Test void lowBatteryStopsActiveAndWaitingReplaysAcknowledgeAndDisabledCommandsDeadLetter() throws Exception {
        when(simulationClock.getAsLong()).thenAnswer(call -> time.get());
        var active = SimulationFleetTest.command("R-01", 1, RobotBreakdownTest.route(97));
        var waiting = SimulationFleetTest.command("R-01", 2, new GridPoint(0, 1));
        var unknown = SimulationFleetTest.command("R-01", 3, new GridPoint(1, 0));
        var attempts = new CopyOnWriteArrayList<Integer>();
        var sends = new CopyOnWriteArrayList<MissionAbortedPublisher.Publication>();
        doAnswer(call -> {
            MissionAbortedPublisher.Publication publication = call.getArgument(0);
            sends.add(publication);
            call.callRealMethod();
            if (sends.size() == 1) throw new IllegalStateException("commit succeeded but acknowledgement lost");
            return null;
        }).when(abortPublisher).publish(any());
        doAnswer(call -> {
            Message message = call.getArgument(0);
            if (unknown.getOrderId().equals(message.getStringProperty(MessageHeaders.ORDER_ID)))
                attempts.add(message.getIntProperty("JMSXDeliveryCount"));
            return call.callRealMethod();
        }).when(listener).onMessage(any());
        try (var connection = factory.createConnection(); var session = connection.createSession()) {
            connection.start();
            try (var telemetry = session.createConsumer(session.createQueue(Addresses.fqqn(
                         Addresses.ROBOT_TELEMETRY, Addresses.QUEUE_DISPATCH_TELEMETRY)));
                 var aborts = session.createConsumer(session.createQueue(Addresses.fqqn(
                         Addresses.EVENTS, Addresses.QUEUE_ORDER_SERVICE)), "eventType='MissionAborted'");
                 var dlq = session.createConsumer(session.createQueue(Addresses.DLQ), "orderId='" + unknown.getOrderId() + "'")) {
                send(session, messages, active, "active"); send(session, messages, waiting, "waiting");
                await().atMost(Duration.ofSeconds(5)).until(() -> fleet.snapshot("R-01").lastAcceptedSeq() == 2);
                for (int second = 1; second <= 96; second++) {
                    time.set(TimeUnit.SECONDS.toNanos(second));
                    if (second == 96) assertThatThrownBy(() -> fleet.tick("R-01")).hasMessageContaining("acknowledgement lost");
                    else fleet.tick("R-01");
                    var message = telemetry.receive(2000);
                    assertThat(message).isNotNull();
                    var reading = messages.fromMessage(message, RobotTelemetry.class);
                    assertThat(reading.getX()).isEqualTo(second);
                    assertThat(reading.getBattery()).isEqualTo(100 - second);
                    assertThat(reading.getSchema().getFields()).hasSize(4);
                    assertThat(message.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
                    assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("active");
                    assertThat(message.getJMSCorrelationID()).isEqualTo("active-correlation");
                    if (second == 95) assertThat(fleet.snapshot("R-01").disabled()).isFalse();
                }
                var disabled = fleet.snapshot("R-01");
                assertThat(disabled.disabled()).isTrue();
                assertThat(disabled.activeMission()).isNull(); assertThat(disabled.waiting()).isFalse();
                assertThat(disabled.abortedMissions()).extracting(a -> a.execution().command().missionId())
                        .containsExactly(active.getMissionId(), waiting.getMissionId());
                for (int i = 0; i < 2; i++) {
                    var message = aborts.receive(3000);
                    assertThat(message).isNotNull();
                    var event = messages.fromMessage(message, MissionAborted.class);
                    var retained = disabled.abortedMissions().get(i);
                    assertThat(event.getEventId()).isEqualTo(retained.eventId());
                    assertThat(event.getOccurredAt().toEpochMilli()).isEqualTo(retained.occurredAt().toEpochMilli());
                    assertThat(event.getMissionId()).isEqualTo(retained.execution().command().missionId());
                    assertThat(event.getOrderId()).isEqualTo(retained.execution().command().orderId());
                    assertThat(event.getRobotId()).isEqualTo("R-01");
                    assertThat(event.getReason()).isEqualTo(AbortReason.LOW_BATTERY);
                    assertThat(event.getDetail()).isEqualTo(retained.detail());
                    assertThat(message.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
                    assertThat(message.getStringProperty(MessageHeaders.EVENT_TYPE)).isEqualTo("MissionAborted");
                    assertThat(message.getStringProperty(MessageHeaders.ORDER_ID)).isEqualTo(event.getOrderId());
                    assertThat(message.getStringProperty(MessageHeaders.ROBOT_ID)).isEqualTo("R-01");
                    assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo(retained.execution().traceId());
                    assertThat(message.getJMSCorrelationID()).isEqualTo(retained.execution().correlationId());
                    assertThat(message.getStringProperty("_AMQ_DUPL_ID")).isEqualTo("robot-sim:mission-aborted:" + event.getEventId());
                }
                send(session, messages, active, "replay-active"); send(session, messages, waiting, "replay-waiting");
                verify(listener, timeout(5000).times(4)).onMessage(any());
                send(session, messages, unknown, "disabled-new");
                var dead = dlq.receive(12000);
                assertThat(dead).isNotNull(); assertThat(attempts).containsExactly(1, 2, 3);
                assertThat(messages.fromMessage(dead, MissionCommand.class)).isEqualTo(unknown);
                assertThat(dead.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("disabled-new");
                assertThat(dlq.receive(300)).isNull();
                time.set(TimeUnit.SECONDS.toNanos(100)); fleet.tick("R-01");
                assertThat(fleet.snapshot("R-01")).isEqualTo(disabled);
                assertThat(telemetry.receive(300)).isNull();
                var other = SimulationFleetTest.command("R-02", 1, new GridPoint(0, 1));
                send(session, messages, other, "other");
                await().atMost(Duration.ofSeconds(5)).until(() -> fleet.snapshot("R-02").lastAcceptedSeq() == 1);
                time.addAndGet(TimeUnit.SECONDS.toNanos(1)); fleet.tick("R-02");
                assertThat(messages.fromMessage(telemetry.receive(2000), RobotTelemetry.class).getRobotId()).isEqualTo("R-02");
                assertThat(fleet.snapshot("R-02").battery()).isEqualTo(99);
                assertThat(sends).hasSize(3);
                assertThat(sends.get(2)).isSameAs(sends.get(0));
                assertThat(sends.get(2).payload()).isEqualTo(sends.get(0).payload());
                assertThat(aborts.receive(500)).as("Ambiguous commit retry is deduplicated; replays create no new aborts").isNull();
            }
        }
    }
}
