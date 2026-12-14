package tn.rnu.eniso.doserunner.robotsim;

import jakarta.jms.DeliveryMode;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.TimeUnit;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;
import static org.assertj.core.api.Assertions.*;

/** Explicit CLI demo, outside the Maven test lifecycle; only creates isolated fixtures. */
public final class RobotBreakdownDemo {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Usage: RobotBreakdownDemo <simulator.jar> <new-evidence-directory>");
        var jar = Path.of(args[0]).toAbsolutePath();
        if (!Files.isRegularFile(jar)) throw new IllegalArgumentException("Missing simulator JAR");
        var evidence = Files.createDirectory(Path.of(args[1]).toAbsolutePath());
        var log = evidence.resolve("robot.log");
        var started = Instant.now();
        var active = SimulationFleetTest.command("R-01", 1, RobotBreakdownTest.route(97));
        var waiting = SimulationFleetTest.command("R-01", 2, new GridPoint(0, 1));
        var unknown = SimulationFleetTest.command("R-01", 3, new GridPoint(1, 0));
        var other = SimulationFleetTest.command("R-02", 1, new GridPoint(0, 1));
        Files.writeString(evidence.resolve("commands.txt"), active + "\n" + waiting + "\n" + unknown + "\n" + other + "\n");
        try (var broker = RobotBreakdownIT.broker()) {
            broker.start();
            var url = "tcp://" + broker.getHost() + ":" + broker.getMappedPort(61616) + "?callTimeout=2000&reconnectAttempts=0";
            Files.writeString(evidence.resolve("fixture.txt"), "broker=" + broker.getContainerId() + "\nurl=" + url + "\njar=" + jar + "\nstarted=" + started + "\n");
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", jar.toString());
            builder.environment().put("SPRING_ARTEMIS_BROKER_URL", url);
            builder.environment().put("SPRING_ARTEMIS_USER", "c020");
            builder.environment().put("SPRING_ARTEMIS_PASSWORD", "c020-test");
            builder.environment().put("SERVER_PORT", "0");
            builder.redirectErrorStream(true).redirectOutput(log.toFile());
            Process simulator = null;
            try (var factory = new ActiveMQConnectionFactory(url);
                 var connection = factory.createConnection("c020", "c020-test");
                 var session = connection.createSession()) {
                connection.start();
                var messages = new AvroJmsMessages(AvroMessageCodec.forContracts());
                try (var telemetry = session.createConsumer(session.createQueue(Addresses.fqqn(
                             Addresses.ROBOT_TELEMETRY, Addresses.QUEUE_DISPATCH_TELEMETRY)));
                     var aborts = session.createConsumer(session.createQueue(Addresses.fqqn(
                             Addresses.EVENTS, Addresses.QUEUE_ORDER_SERVICE)), "eventType='MissionAborted'");
                     var dlq = session.createConsumer(session.createQueue(Addresses.DLQ))) {
                    simulator = builder.start();
                    RobotBreakdownIT.send(session, messages, active, "demo-active");
                    RobotBreakdownIT.send(session, messages, waiting, "demo-waiting");
                    long previous = 0;
                    try (var readings = Files.newBufferedWriter(evidence.resolve("telemetry.txt"))) {
                        for (int cell = 1; cell <= 96; cell++) {
                            var message = telemetry.receive(cell == 1 ? 30000 : 5000);
                            assertThat(message).as("Telemetry cell %s", cell).isNotNull();
                            long now = System.nanoTime();
                            if (previous != 0) assertThat((now - previous) / 1e9).isBetween(0.8, 3.0);
                            previous = now;
                            var reading = messages.fromMessage(message, RobotTelemetry.class);
                            assertThat(reading.getRobotId()).isEqualTo("R-01");
                            assertThat(reading.getX()).isEqualTo(cell); assertThat(reading.getY()).isZero();
                            assertThat(reading.getBattery()).isEqualTo(100 - cell);
                            assertThat(reading.getSchema().getFields()).hasSize(4);
                            assertThat(message.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
                            assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("demo-active");
                            readings.write(Instant.now() + " " + reading + "\n"); readings.flush();
                            if (cell == 95 || cell == 96) System.out.println("C020 " + reading);
                        }
                    }
                    assertThat(telemetry.receive(2000)).as("No cell97 or waiting movement").isNull();
                    RobotBreakdownIT.send(session, messages, active, "demo-replay-active");
                    RobotBreakdownIT.send(session, messages, waiting, "demo-replay-waiting");
                    RobotBreakdownIT.send(session, messages, unknown, "demo-disabled-new");
                    var dead = dlq.receive(12000);
                    assertThat(dead).isNotNull();
                    assertThat(messages.fromMessage(dead, tn.rnu.eniso.doserunner.contracts.robot.MissionCommand.class)).isEqualTo(unknown);
                    RobotBreakdownIT.send(session, messages, other, "demo-other");
                    assertThat(messages.fromMessage(telemetry.receive(5000), RobotTelemetry.class).getRobotId()).isEqualTo("R-02");
                    assertThat(telemetry.receive(2000)).as("Disabled robot remains stopped").isNull();
                    try (var events = Files.newBufferedWriter(evidence.resolve("aborts.txt"))) {
                        for (var command : java.util.List.of(active, waiting)) {
                            var message = aborts.receive(5000);
                            assertThat(message).isNotNull();
                            var event = messages.fromMessage(message, MissionAborted.class);
                            assertThat(event.getMissionId()).isEqualTo(command.getMissionId());
                            assertThat(event.getOrderId()).isEqualTo(command.getOrderId());
                            assertThat(event.getRobotId()).isEqualTo("R-01");
                            assertThat(event.getReason()).isEqualTo(AbortReason.LOW_BATTERY);
                            assertThat(message.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
                            String trace = command == active ? "demo-active" : "demo-waiting";
                            assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo(trace);
                            assertThat(message.getJMSCorrelationID()).isEqualTo(trace + "-correlation");
                            assertThat(message.getStringProperty(MessageHeaders.EVENT_TYPE)).isEqualTo("MissionAborted");
                            assertThat(message.getStringProperty(MessageHeaders.ORDER_ID)).isEqualTo(event.getOrderId());
                            assertThat(message.getStringProperty(MessageHeaders.ROBOT_ID)).isEqualTo("R-01");
                            assertThat(message.getStringProperty("_AMQ_DUPL_ID")).isEqualTo("robot-sim:mission-aborted:" + event.getEventId());
                            events.write(event + " traceId=" + trace + " correlationId=" + message.getJMSCorrelationID() + "\n");
                            System.out.println("C020 persistent " + event);
                        }
                    }
                    assertThat(aborts.receive(500)).as("Replays produce no additional aborts").isNull();
                    var text = Files.readString(log);
                    assertThat(text.lines().filter(s -> s.contains("Local abort ")).count()).isEqualTo(2);
                    for (var command : java.util.List.of(active, waiting)) {
                        assertThat(text).contains("mission=" + command.getMissionId() + " order=" + command.getOrderId());
                        assertThat(text).doesNotContain("Mission " + command.getMissionId() + " completed");
                    }
                    assertThat(text).contains("traceId=demo-replay-active", "traceId=demo-replay-waiting", "MissionCommand replay acknowledged");
                    assertThat(text.lines().filter(s -> s.contains("Robot disabled after low-battery breakdown")).count()).isEqualTo(3);
                    Files.writeString(evidence.resolve("result.txt"), "PASS C020\nstarted=" + started + "\nfinished=" + Instant.now()
                            + "\nrobotPid=" + simulator.pid() + "\nlastCell=96 battery=4\nactiveAndWaitingLocalAborts=2\nreplaysAcknowledged=true\ndisabledNewCommand=DLQ\notherRobotMovedAfterBreakdown=true\nMissionAbortedPublished=2 persistent, original correlation\n");
                    System.out.println("PASS C020: disabled at4, two persistent correlated aborts, replay/DLQ and independent movement");
                }
            } finally {
                if (simulator != null) {
                    simulator.destroy();
                    if (!simulator.waitFor(10, TimeUnit.SECONDS)) {
                        simulator.destroyForcibly();
                        if (!simulator.waitFor(10, TimeUnit.SECONDS)) throw new IllegalStateException("Demo simulator did not stop");
                    }
                    Files.writeString(evidence.resolve("shutdown.txt"), "simulatorAlive=" + simulator.isAlive() + "\nexit=" + simulator.exitValue() + "\n");
                }
                Files.writeString(evidence.resolve("broker.log"), broker.getLogs());
            }
        }
    }
}
