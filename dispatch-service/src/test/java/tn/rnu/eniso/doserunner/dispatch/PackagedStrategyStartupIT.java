package tn.rnu.eniso.doserunner.dispatch;

import io.grpc.CallOptions;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import java.net.ServerSocket;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tn.rnu.eniso.doserunner.contracts.common.*;
import tn.rnu.eniso.doserunner.contracts.grpc.*;
import static org.assertj.core.api.Assertions.*;

class PackagedStrategyStartupIT extends PostgresTestSupport {
    final Path application = Path.of(System.getProperty("packaged.application")).toAbsolutePath();

    @ParameterizedTest @ValueSource(strings = {"unset", "v1", "v2"})
    void executableApplicationStartsAndUsesSelectedStrategyOverRealGrpc(String selection) throws Exception {
        int port = unusedPort();
        Path log = application.resolveSibling("c017-startup-" + selection + ".log");
        Process process = start(application, selection.equals("unset") ? null : selection, port, log);
        try {
            awaitStartup(process, log);
            try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                 var statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM fleet_reservations");
                statement.executeUpdate("DELETE FROM dispatch_inbox");
                statement.executeUpdate("DELETE FROM dispatch_outbox");
                statement.executeUpdate("DELETE FROM missions");
                statement.executeUpdate("UPDATE robots SET status='IDLE', x=0, y=0, battery=20 WHERE id='R-01'");
                statement.executeUpdate("UPDATE robots SET status='IDLE', x=5, y=0, battery=100 WHERE id='R-02'");
                statement.executeUpdate("UPDATE robots SET status='OFFLINE' WHERE id='R-03'");
            }
            var channel = NettyChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
            try {
                var order = new OrderRef(UUID.randomUUID().toString());
                var destination = new Location("WARD", null, new GridPoint(3, 4));
                var reply = ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.GET_ETA,
                        CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS), new EtaRequest(order, destination, false));
                String expected = selection.equals("v2") ? "R-02" : "R-01";
                assertThat(reply.getRobot().getRobotId()).isEqualTo(expected);
                assertThat(reply.getEtaSeconds()).isEqualTo(7);
                var held = ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.RESERVE_ROBOT,
                        CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS), new ReserveRequest(order, destination, false, 120));
                assertThat(held.getRobot().getRobotId()).isEqualTo(expected);
                System.out.println("C017 packaged startup " + selection + ": GetEta/ReserveRobot=" + expected
                        + ", ETA=7; " + log);
            } finally { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
        } finally { stop(process); }
    }

    @ParameterizedTest @ValueSource(strings = {"", "v3"})
    void executableApplicationRejectsInvalidSelectionWithoutFallback(String selection) throws Exception {
        Path log = application.resolveSibling("c017-startup-invalid-" + (selection.isEmpty() ? "blank" : selection) + ".log");
        Process process = start(application, selection, unusedPort(), log);
        try {
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("invalid configuration exits").isTrue();
            assertThat(process.exitValue()).isNotZero();
            assertThat(Files.readString(log)).contains("Invalid DISPATCH_STRATEGY").doesNotContain("Started DispatchServiceApplication");
        } finally { stop(process); }
    }

    @Test void executableApplicationRejectsMissingSelectedPlugin() throws Exception {
        Path withoutPlugin = applicationWithPlugins("c017-without-v2.jar", List.of());
        Path log = application.resolveSibling("c017-startup-missing-v2.log");
        Process process = start(withoutPlugin, "v2", unusedPort(), log);
        try {
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isNotZero();
            assertThat(Files.readString(log)).contains("Expected exactly one DispatchStrategy provider for v2; found 0")
                    .doesNotContain("Started DispatchServiceApplication");
        } finally { stop(process); Files.deleteIfExists(withoutPlugin); }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void executableApplicationRejectsDuplicateSelectedPluginInEitherOrder(boolean reversed) throws Exception {
        var plugins = new ArrayList<>(List.of("BOOT-INF/lib/c017-plugin-a.jar", "BOOT-INF/lib/c017-plugin-b.jar"));
        if (reversed) Collections.reverse(plugins);
        Path duplicatePlugin = applicationWithPlugins("c017-duplicate-v2-" + reversed + ".jar", plugins);
        Path log = application.resolveSibling("c017-startup-duplicate-v2-" + reversed + ".log");
        Process process = start(duplicatePlugin, "v2", unusedPort(), log);
        try {
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("ambiguous provider exits").isTrue();
            assertThat(process.exitValue()).isNotZero();
            assertThat(Files.readString(log)).contains("Multiple classpath origins for DispatchStrategy provider v2",
                            "c017-plugin-a.jar", "c017-plugin-b.jar")
                    .containsSubsequence("Multiple classpath origins", plugins.getFirst(), plugins.getLast())
                    .doesNotContain("Started DispatchServiceApplication");
        } finally { stop(process); Files.deleteIfExists(duplicatePlugin); }
    }

    private Path applicationWithPlugins(String name, List<String> pluginNames) throws Exception {
        Path rewritten = application.resolveSibling(name);
        boolean foundPlugin = false;
        try (var input = new ZipFile(application.toFile());
             var output = new ZipOutputStream(Files.newOutputStream(rewritten))) {
            var entries = input.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.getName().startsWith("BOOT-INF/lib/dispatch-strategy-v2-")) {
                    foundPlugin = true;
                    for (String pluginName : pluginNames) copyEntry(input, entry, output, pluginName);
                } else if (!entry.getName().equals("BOOT-INF/classpath.idx") && !entry.getName().equals("BOOT-INF/layers.idx")) {
                    copyEntry(input, entry, output, entry.getName());
                }
            }
        }
        assertThat(foundPlugin).as("fixture contains the real v2 plugin").isTrue();
        return rewritten;
    }

    private static void copyEntry(ZipFile input, ZipEntry entry, ZipOutputStream output, String name) throws Exception {
        var copy = new ZipEntry(name);
        if (entry.getMethod() == ZipEntry.STORED) {
            copy.setMethod(ZipEntry.STORED); copy.setSize(entry.getSize()); copy.setCrc(entry.getCrc());
        }
        output.putNextEntry(copy);
        try (var content = input.getInputStream(entry)) { content.transferTo(output); }
        output.closeEntry();
    }

    private Process start(Path jar, String selection, int port, Path log) throws Exception {
        var command = List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", jar.toString(),
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--server.port=0", "--dispatch.grpc.enabled=true",
                "--dispatch.grpc.address=127.0.0.1", "--dispatch.grpc.port=" + port,
                "--dispatch.messaging.listener-enabled=false", "--dispatch.messaging.relay-enabled=false",
                "--management.health.jms.enabled=false");
        var builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().remove("DISPATCH_STRATEGY");
        builder.environment().remove("SPRING_APPLICATION_JSON");
        builder.environment().remove("SPRING_PROFILES_ACTIVE");
        if (selection != null) builder.environment().put("DISPATCH_STRATEGY", selection);
        return builder.start();
    }
    private void awaitStartup(Process process, Path log) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (process.isAlive() && System.nanoTime() < deadline) {
            if (Files.readString(log).contains("Started DispatchServiceApplication")) return;
            Thread.sleep(100);
        }
        fail("Packaged application did not start: " + Files.readString(log));
    }
    private static int unusedPort() throws Exception {
        try (var socket = new ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) { return socket.getLocalPort(); }
    }
    private static void stop(Process process) throws Exception {
        process.destroy();
        if (!process.waitFor(10, TimeUnit.SECONDS)) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
        assertThat(process.isAlive()).as("packaged application is stopped").isFalse();
    }
}
