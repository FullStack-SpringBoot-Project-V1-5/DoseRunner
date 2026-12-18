package tn.rnu.eniso.doserunner.dispatch.config;

import java.io.IOException;
import java.net.URL;
import java.util.Collections;
import java.util.ServiceLoader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tn.rnu.eniso.doserunner.dispatch.bo.DispatchStrategy;
import tn.rnu.eniso.doserunner.dispatch.bo.NearestIdleRobotStrategy;

@Configuration
public class DispatchConfiguration {
    @Bean
    java.time.Clock fleetClock() { return java.time.Clock.systemUTC(); }
    @Bean
    DispatchStrategy dispatchStrategy(@Value("${dispatch.strategy:v1}") String version) throws IOException {
        String type = switch (version) {
            case "v1" -> NearestIdleRobotStrategy.class.getName();
            case "v2" -> "tn.rnu.eniso.doserunner.dispatch.strategy.v2.LoadAwareStrategy";
            default -> throw new IllegalArgumentException("Invalid DISPATCH_STRATEGY: expected v1 or v2");
        };
        String resource = type.replace('.', '/') + ".class";
        var loader = Thread.currentThread().getContextClassLoader();
        var resources = loader == null ? ClassLoader.getSystemResources(resource) : loader.getResources(resource);
        // ServiceLoader deduplicates provider names, hiding conflicting JARs (including Boot nested JARs).
        var origins = Collections.list(resources).stream().map(URL::toExternalForm).distinct().toList();
        if (origins.size() > 1)
            throw new IllegalStateException("Multiple classpath origins for DispatchStrategy provider " + version + ": " + origins);
        var providers = ServiceLoader.load(DispatchStrategy.class).stream()
                .filter(provider -> provider.type().getName().equals(type)).toList();
        if (providers.size() != 1)
            throw new IllegalStateException("Expected exactly one DispatchStrategy provider for " + version
                    + "; found " + providers.size());
        return providers.getFirst().get();
    }
}
