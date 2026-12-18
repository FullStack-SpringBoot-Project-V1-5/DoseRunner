package tn.rnu.eniso.doserunner.order.config;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeadersGrpcClientInterceptor;
import tn.rnu.eniso.doserunner.order.fleet.FleetEtaClient;

import java.util.Set;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FleetClientProperties.class)
public class FleetClientConfig {

    private static final Set<Status.Code> TRANSIENT_CODES = Set.of(Status.Code.UNAVAILABLE,
            Status.Code.DEADLINE_EXCEEDED, Status.Code.RESOURCE_EXHAUSTED);

    @Bean(destroyMethod = "shutdownNow")
    public ManagedChannel fleetChannel(FleetClientProperties properties) {
        return NettyChannelBuilder.forAddress(properties.host(), properties.port())
                .usePlaintext()
                .intercept(new TraceHeadersGrpcClientInterceptor())
                .build();
    }

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry(FleetClientProperties properties) {
        return CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(properties.slidingWindowSize())
                .minimumNumberOfCalls(properties.minimumNumberOfCalls())
                .failureRateThreshold(properties.failureRateThreshold())
                .waitDurationInOpenState(properties.waitInOpenState())
                .permittedNumberOfCallsInHalfOpenState(1)
                .recordExceptions(StatusRuntimeException.class)
                .build());
    }

    @Bean
    public RetryRegistry retryRegistry(FleetClientProperties properties) {
        return RetryRegistry.of(RetryConfig.custom()
                .maxAttempts(properties.maxAttempts())
                .waitDuration(properties.retryWait())
                .retryOnException(FleetClientConfig::isTransient)
                .build());
    }

    @Bean
    public FleetEtaClient fleetEtaClient(ManagedChannel fleetChannel, CircuitBreakerRegistry circuitBreakers,
                                         RetryRegistry retries, FleetClientProperties properties) {
        return new FleetEtaClient(fleetChannel, properties.deadline(),
                circuitBreakers.circuitBreaker(FleetEtaClient.CIRCUIT_BREAKER_NAME),
                retries.retry(FleetEtaClient.CIRCUIT_BREAKER_NAME));
    }

    @Bean
    public MeterBinder circuitBreakerMetrics(CircuitBreakerRegistry circuitBreakers) {
        return TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(circuitBreakers);
    }

    @Bean
    public MeterBinder retryMetrics(RetryRegistry retries) {
        return TaggedRetryMetrics.ofRetryRegistry(retries);
    }

    static boolean isTransient(Throwable error) {
        return error instanceof StatusRuntimeException failure
                && TRANSIENT_CODES.contains(failure.getStatus().getCode());
    }
}
