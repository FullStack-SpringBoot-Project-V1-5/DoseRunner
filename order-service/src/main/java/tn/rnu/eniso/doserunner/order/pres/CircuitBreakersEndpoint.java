package tn.rnu.eniso.doserunner.order.pres;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.TreeMap;

@Component
@Endpoint(id = "circuitbreakers")
public class CircuitBreakersEndpoint {

    private final CircuitBreakerRegistry registry;

    public CircuitBreakersEndpoint(CircuitBreakerRegistry registry) {
        this.registry = registry;
    }

    @ReadOperation
    public Map<String, CircuitBreakerState> circuitBreakers() {
        Map<String, CircuitBreakerState> states = new TreeMap<>();
        registry.getAllCircuitBreakers().forEach(breaker -> states.put(breaker.getName(), stateOf(breaker)));
        return states;
    }

    private static CircuitBreakerState stateOf(CircuitBreaker breaker) {
        CircuitBreaker.Metrics metrics = breaker.getMetrics();
        return new CircuitBreakerState(breaker.getState().name(), metrics.getFailureRate(),
                metrics.getNumberOfBufferedCalls(), metrics.getNumberOfFailedCalls(),
                metrics.getNumberOfNotPermittedCalls());
    }

    public record CircuitBreakerState(String state, float failureRate, int bufferedCalls, int failedCalls,
                                      long notPermittedCalls) {
    }
}
