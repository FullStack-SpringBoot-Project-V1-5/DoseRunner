package tn.rnu.eniso.doserunner.dispatch.bo;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tn.rnu.eniso.doserunner.dispatch.dao.RobotStatus;
import static org.assertj.core.api.Assertions.*;

class DispatchStrategyCompatibilityTest {
    @TempDir Path temporary;

    @Test void providerCompiledAgainstOldInterfaceRunsWithNewSpiWithoutRecompilation() throws Exception {
        Path api = temporary.resolve("DispatchStrategy.java");
        Files.writeString(api, """
                package tn.rnu.eniso.doserunner.dispatch.bo;
                import java.util.*;
                public interface DispatchStrategy {
                    Optional<RobotCandidate> select(Collection<RobotCandidate> candidates, int x, int y);
                }
                """);
        Path provider = temporary.resolve("LegacyStrategy.java");
        Files.writeString(provider, """
                package legacy;
                import java.util.*;
                import tn.rnu.eniso.doserunner.dispatch.bo.*;
                public class LegacyStrategy implements DispatchStrategy {
                    public Optional<RobotCandidate> select(Collection<RobotCandidate> candidates, int x, int y) {
                        return candidates.stream().findFirst();
                    }
                }
                """);
        String currentApi = Path.of(DispatchStrategy.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, "-cp", currentApi,
                "-d", temporary.toString(), api.toString(), provider.toString())).isZero();
        Files.delete(temporary.resolve("tn/rnu/eniso/doserunner/dispatch/bo/DispatchStrategy.class"));
        try (var loader = new URLClassLoader(new URL[]{temporary.toUri().toURL()}, DispatchStrategy.class.getClassLoader())) {
            var old = (DispatchStrategy) loader.loadClass("legacy.LegacyStrategy").getConstructor().newInstance();
            var r = new RobotCandidate("R", 0, 0, 100, RobotStatus.IDLE);
            assertThat(old.requiresWorkload()).isFalse();
            assertThat(old.select(List.of(r), 0, 0, Map.of())).contains(r);
        }
    }
}
