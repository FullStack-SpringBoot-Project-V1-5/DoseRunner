package tn.rnu.eniso.doserunner.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("doserunner.order.fleet")
public record FleetClientProperties(
        @DefaultValue("localhost") String host,
        @DefaultValue("9090") int port,
        @DefaultValue("1s") Duration deadline,
        @DefaultValue("2") int maxAttempts,
        @DefaultValue("200ms") Duration retryWait,
        @DefaultValue("50") float failureRateThreshold,
        @DefaultValue("10") int slidingWindowSize,
        @DefaultValue("4") int minimumNumberOfCalls,
        @DefaultValue("10s") Duration waitInOpenState) {

    public FleetClientProperties {
        if (deadline.isNegative() || deadline.isZero()) {
            throw new IllegalArgumentException("doserunner.order.fleet.deadline must be positive");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("doserunner.order.fleet.max-attempts must be >= 1");
        }
    }
}
