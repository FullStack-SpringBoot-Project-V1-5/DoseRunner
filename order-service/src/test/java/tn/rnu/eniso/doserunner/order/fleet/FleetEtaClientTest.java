package tn.rnu.eniso.doserunner.order.fleet;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ServerCalls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.common.OrderRef;
import tn.rnu.eniso.doserunner.contracts.common.RobotRef;
import tn.rnu.eniso.doserunner.contracts.grpc.EtaReply;
import tn.rnu.eniso.doserunner.contracts.grpc.EtaRequest;
import tn.rnu.eniso.doserunner.contracts.grpc.FleetServiceDescriptors;
import tn.rnu.eniso.doserunner.order.config.FleetClientConfig;
import tn.rnu.eniso.doserunner.order.config.FleetClientProperties;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class FleetEtaClientTest {

    private static final UUID ORDER_ID = UUID.fromString("6f1c2a52-6a0b-4a1f-9c1e-2b5d1c0e7a10");

    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<EtaRequest> lastRequest = new AtomicReference<>();
    private final AtomicReference<DispatchBehaviour> behaviour = new AtomicReference<>();

    private Server server;
    private ManagedChannel channel;
    private CircuitBreaker circuitBreaker;
    private FleetEtaClient client;

    @BeforeEach
    void startFakeDispatch() throws Exception {
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name)
                .addService(ServerServiceDefinition.builder(FleetServiceDescriptors.SERVICE_NAME)
                        .addMethod(FleetServiceDescriptors.GET_ETA, ServerCalls.asyncUnaryCall((request, reply) -> {
                            calls.incrementAndGet();
                            lastRequest.set(request);
                            behaviour.get().answer(request, reply);
                        }))
                        .build())
                .build().start();
        channel = InProcessChannelBuilder.forName(name).build();
        useClientWith(Duration.ofSeconds(10));
    }

    @AfterEach
    void stopFakeDispatch() throws Exception {
        channel.shutdownNow().awaitTermination(1, TimeUnit.SECONDS);
        server.shutdownNow().awaitTermination(1, TimeUnit.SECONDS);
    }

    @Test
    void anAvailableRobotGivesAnEstimateForTheOrderDestination() {
        behaviour.set(replying(true, 42, "R-01"));

        EtaEstimate estimate = client.estimate(ORDER_ID, "CARDIO-2", "214", 12, 3, true);

        assertThat(estimate).isEqualTo(EtaEstimate.available(42, "R-01"));
        EtaRequest request = lastRequest.get();
        assertThat(request.getOrder().getOrderId()).isEqualTo(ORDER_ID.toString());
        assertThat(request.getDestination().getWard()).isEqualTo("CARDIO-2");
        assertThat(request.getDestination().getRoom()).isEqualTo("214");
        assertThat(request.getDestination().getPoint().getX()).isEqualTo(12);
        assertThat(request.getDestination().getPoint().getY()).isEqualTo(3);
        assertThat(request.getControlled()).isTrue();
    }

    @Test
    void noFreeRobotIsReportedAsSuch() {
        behaviour.set(replying(false, null, null));

        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.noRobotFree());
    }

    @Test
    void anUnavailableDispatchIsRetriedOnceThenFallsBack() {
        behaviour.set(failingWith(Status.UNAVAILABLE));

        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.dispatchUnreachable());
        assertThat(calls).hasValue(2);
    }

    @Test
    void aNonTransientErrorIsNotRetried() {
        behaviour.set(failingWith(Status.INVALID_ARGUMENT));

        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.dispatchUnreachable());
        assertThat(calls).hasValue(1);
    }

    @Test
    void aSlowDispatchHitsTheDeadlineInsteadOfBlockingTheNurse() {
        behaviour.set((request, reply) -> {
            sleep(Duration.ofMillis(400));
            reply.onNext(EtaReply.newBuilder().setOrder(request.getOrder()).setAvailable(true).setEtaSeconds(5)
                    .build());
            reply.onCompleted();
        });

        long started = System.nanoTime();
        EtaEstimate estimate = client.estimate(ORDER_ID, "ER", null, 1, 1, false);

        assertThat(estimate).isEqualTo(EtaEstimate.dispatchUnreachable());
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void repeatedFailuresOpenTheCircuitAndStopCallingDispatch() {
        behaviour.set(failingWith(Status.UNAVAILABLE));

        client.estimate(ORDER_ID, "ER", null, 1, 1, false);
        client.estimate(ORDER_ID, "ER", null, 1, 1, false);
        int callsWhenOpened = calls.get();

        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.dispatchUnreachable());
        assertThat(calls).hasValue(callsWhenOpened);
    }

    @Test
    void halfTheAttemptsHittingTheDeadlineOpenTheBreakerEvenThoughEachRetryAnswered() {
        AtomicInteger attempt = new AtomicInteger();
        DispatchBehaviour answering = replying(true, 9, "R-02");
        behaviour.set((request, reply) -> {
            if (attempt.getAndIncrement() % 2 == 0) {
                sleep(Duration.ofMillis(300));
            }
            answering.answer(request, reply);
        });

        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.available(9, "R-02"));
        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.available(9, "R-02"));

        assertThat(circuitBreaker.getMetrics().getFailureRate()).isEqualTo(50f);
        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.dispatchUnreachable());
    }

    @Test
    void theCircuitClosesAgainOnceDispatchAnswers() {
        useClientWith(Duration.ofMillis(100));
        behaviour.set(failingWith(Status.UNAVAILABLE));
        client.estimate(ORDER_ID, "ER", null, 1, 1, false);
        client.estimate(ORDER_ID, "ER", null, 1, 1, false);
        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        behaviour.set(replying(true, 7, "R-03"));
        sleep(Duration.ofMillis(150));

        assertThat(client.estimate(ORDER_ID, "ER", null, 1, 1, false)).isEqualTo(EtaEstimate.available(7, "R-03"));
        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    private void useClientWith(Duration waitInOpenState) {
        FleetClientProperties properties = new FleetClientProperties("in-process", 0, Duration.ofMillis(100), 2,
                Duration.ofMillis(10), 50, 10, 4, waitInOpenState);
        FleetClientConfig config = new FleetClientConfig();
        CircuitBreakerRegistry registry = config.circuitBreakerRegistry(properties);
        client = config.fleetEtaClient(channel, registry, config.retryRegistry(properties), properties);
        circuitBreaker = registry.circuitBreaker(FleetEtaClient.CIRCUIT_BREAKER_NAME);
    }

    private static DispatchBehaviour replying(boolean available, Integer etaSeconds, String robotId) {
        return (request, reply) -> {
            reply.onNext(EtaReply.newBuilder()
                    .setOrder(new OrderRef(request.getOrder().getOrderId()))
                    .setAvailable(available)
                    .setEtaSeconds(etaSeconds)
                    .setRobot(robotId == null ? null : new RobotRef(robotId))
                    .build());
            reply.onCompleted();
        };
    }

    private static DispatchBehaviour failingWith(Status status) {
        return (request, reply) -> reply.onError(status.asRuntimeException());
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    @FunctionalInterface
    private interface DispatchBehaviour {
        void answer(EtaRequest request, io.grpc.stub.StreamObserver<EtaReply> reply);
    }
}
