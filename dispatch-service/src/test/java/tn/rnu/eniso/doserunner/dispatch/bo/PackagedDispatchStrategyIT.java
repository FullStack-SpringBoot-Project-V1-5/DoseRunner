package tn.rnu.eniso.doserunner.dispatch.bo;

import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Map;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PackagedDispatchStrategyIT {
    @TempDir Path temporary;
    @Test
    void discoversAndExecutesProviderFromExecutableJar() throws Exception {
        Path jar = Path.of(System.getProperty("packaged.application")).toAbsolutePath();
        assertThat(jar).isRegularFile();
        URL classes = URI.create("jar:" + jar.toUri() + "!/BOOT-INF/classes/").toURL();
        var urls = new java.util.ArrayList<URL>(); urls.add(classes);
        try (var application = new ZipFile(jar.toFile())) {
            for (String type : List.of("bo/DispatchStrategy", "bo/RobotCandidate", "dao/RobotStatus"))
                assertThat(application.getEntry("BOOT-INF/classes/tn/rnu/eniso/doserunner/dispatch/" + type + ".class"))
                        .as("SPI has one packaged owner").isNull();
            for (String artifact : List.of("dispatch-strategy-spi", "dispatch-strategy-v2")) {
                var entries = application.stream().filter(e -> e.getName().startsWith("BOOT-INF/lib/" + artifact + "-"))
                        .toList();
                assertThat(entries).hasSize(1);
                Path dependency = temporary.resolve(artifact + ".jar");
                try (var input = application.getInputStream(entries.getFirst())) { Files.copy(input, dependency); }
                try (var packaged = new ZipFile(dependency.toFile())) {
                    if (artifact.equals("dispatch-strategy-v2")) {
                        assertThat(packaged.getEntry("META-INF/services/tn.rnu.eniso.doserunner.dispatch.bo.DispatchStrategy"))
                                .isNotNull();
                        assertThat(packaged.stream().map(e -> e.getName())).noneMatch(name ->
                                name.startsWith("org/springframework/") || name.endsWith("/DispatchStrategy.class")
                                        || name.endsWith("/RobotCandidate.class") || name.endsWith("/RobotStatus.class"));
                    }
                }
                urls.add(dependency.toUri().toURL());
            }
        }
        // Only built application/SPI/plugin artifacts are visible; no test-classpath fallback.
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            Class<?> spi = loader.loadClass("tn.rnu.eniso.doserunner.dispatch.bo.DispatchStrategy");
            List<?> providers = ServiceLoader.load(spi, loader).stream().map(ServiceLoader.Provider::get).toList();
            assertThat(spi.getClassLoader()).isSameAs(loader);
            assertThat(providers).extracting(p -> p.getClass().getName()).containsExactlyInAnyOrder(
                    "tn.rnu.eniso.doserunner.dispatch.bo.NearestIdleRobotStrategy",
                    "tn.rnu.eniso.doserunner.dispatch.strategy.v2.LoadAwareStrategy");
            for (Object provider : providers) {
                assertThat(provider.getClass().getClassLoader()).isSameAs(loader);
                assertThat(spi.getMethod("select", Collection.class, int.class, int.class, Map.class)
                        .invoke(provider, List.of(), 0, 0, Map.of())).isEqualTo(Optional.empty());
            }
        }
    }
}
