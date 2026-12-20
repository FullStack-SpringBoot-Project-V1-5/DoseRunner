package tn.rnu.eniso.doserunner.dispatch;

import jakarta.jms.Session;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;
import static org.assertj.core.api.Assertions.*;

/** Run with run-i5.py after packaging the current simulator. */
class NativeRoutingI5IT extends NativeRoutingIT {
    @Override void assertDelivery(Session session, MissionCommand expected) throws Exception {
        Path simulator = Path.of(System.getProperty("i5.simulator.jar"));
        Path log = Path.of(System.getProperty("i5.evidence"), "robot-sim.log");
        assertThat(simulator).isRegularFile();
        try (var telemetry = session.createConsumer(session.createTopic(Addresses.ROBOT_TELEMETRY),
                "robotId='" + expected.getRobotId() + "'")) {
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-jar", simulator.toString(), "--spring.main.web-application-type=none",
                    "--spring.artemis.broker-url=" + brokerUrl(), "--spring.artemis.user=c004",
                    "--spring.artemis.password=c004-test-password")
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                long deadline = System.nanoTime() + Duration.ofSeconds(75).toNanos();
                long first = 0;
                for (var point : expected.getWaypoints()) {
                    var message = telemetry.receive(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
                    assertThat(message).as("simulator telemetry; see %s", log).isNotNull();
                    var position = messages.fromMessage(message, RobotTelemetry.class);
                    assertThat(position.getX()).isEqualTo(point.getX());
                    assertThat(position.getY()).isEqualTo(point.getY());
                    if (first == 0) first = System.nanoTime();
                }
                assertThat(Duration.ofNanos(System.nanoTime() - first)).isGreaterThan(Duration.ofSeconds(20));
                assertThat(process.isAlive()).isTrue();
                System.out.println("C016 joint I5: packaged robot-sim consumed the dispatch command and traversed all 23 native waypoints at one cell/second to CARDIO-2 (12,3)");
            } finally {
                process.destroy();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
                }
            }
        }
    }
}
