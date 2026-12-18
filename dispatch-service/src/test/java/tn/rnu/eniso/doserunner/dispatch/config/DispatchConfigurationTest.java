package tn.rnu.eniso.doserunner.dispatch.config;

import java.io.IOException;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class DispatchConfigurationTest {
    @Test void explicitlySelectsBothProviders() throws Exception {
        var configuration = new DispatchConfiguration();
        assertThat(configuration.dispatchStrategy("v1").getClass().getSimpleName()).isEqualTo("NearestIdleRobotStrategy");
        assertThat(configuration.dispatchStrategy("v2").getClass().getSimpleName()).isEqualTo("LoadAwareStrategy");
    }
    @ParameterizedTest @ValueSource(strings = {"v1", "v2"})
    void repeatedReferencesToSameOriginAreAccepted(String selection) throws Exception {
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        var expected = new DispatchConfiguration().dispatchStrategy(selection).getClass();
        String resource = expected.getName().replace('.', '/') + ".class";
        var repeatingLoader = new ClassLoader(original) {
            @Override public Enumeration<URL> getResources(String name) throws IOException {
                var resources = Collections.list(super.getResources(name));
                if (name.equals(resource)) resources.addAll(Collections.list(super.getResources(name)));
                return Collections.enumeration(resources);
            }
        };
        try {
            thread.setContextClassLoader(repeatingLoader);
            assertThat(new DispatchConfiguration().dispatchStrategy(selection)).isInstanceOf(expected);
        } finally { thread.setContextClassLoader(original); }
    }
    @ParameterizedTest @ValueSource(strings = {"", " ", "V2", "v3", "v2 "})
    void invalidSelectionFailsWithoutFallback(String value) {
        assertThatThrownBy(() -> new DispatchConfiguration().dispatchStrategy(value))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("DISPATCH_STRATEGY");
    }
}
