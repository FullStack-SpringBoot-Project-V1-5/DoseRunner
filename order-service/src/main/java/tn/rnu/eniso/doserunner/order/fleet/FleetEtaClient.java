package tn.rnu.eniso.doserunner.order.fleet;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ClientCalls;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.common.Location;
import tn.rnu.eniso.doserunner.contracts.common.OrderRef;
import tn.rnu.eniso.doserunner.contracts.grpc.EtaReply;
import tn.rnu.eniso.doserunner.contracts.grpc.EtaRequest;
import tn.rnu.eniso.doserunner.contracts.grpc.FleetServiceDescriptors;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public class FleetEtaClient {

    public static final String CIRCUIT_BREAKER_NAME = "dispatch";

    private static final Logger log = LoggerFactory.getLogger(FleetEtaClient.class);

    private final Channel channel;
    private final Duration deadline;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;

    public FleetEtaClient(Channel channel, Duration deadline, CircuitBreaker circuitBreaker, Retry retry) {
        this.channel = channel;
        this.deadline = deadline;
        this.circuitBreaker = circuitBreaker;
        this.retry = retry;
    }

    public EtaEstimate estimate(UUID orderId, String ward, String room, int gridX, int gridY, boolean controlled) {
        EtaRequest request = EtaRequest.newBuilder()
                .setOrder(new OrderRef(orderId.toString()))
                .setDestination(Location.newBuilder().setWard(ward).setRoom(room)
                        .setPoint(new GridPoint(gridX, gridY)).build())
                .setControlled(controlled)
                .build();
        Supplier<EtaReply> protectedCall = Retry.decorateSupplier(retry,
                CircuitBreaker.decorateSupplier(circuitBreaker, () -> getEta(request)));
        try {
            return toEstimate(protectedCall.get());
        } catch (CallNotPermittedException open) {
            log.warn("ETA for order {} not requested: circuit breaker {} is {}", orderId, CIRCUIT_BREAKER_NAME,
                    circuitBreaker.getState());
            return EtaEstimate.dispatchUnreachable();
        } catch (StatusRuntimeException failure) {
            log.warn("ETA for order {} failed with {}, circuit breaker {} is {}", orderId,
                    failure.getStatus().getCode(), CIRCUIT_BREAKER_NAME, circuitBreaker.getState());
            return EtaEstimate.dispatchUnreachable();
        }
    }

    private EtaReply getEta(EtaRequest request) {
        CallOptions options = CallOptions.DEFAULT.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS);
        return ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.GET_ETA, options, request);
    }

    private static EtaEstimate toEstimate(EtaReply reply) {
        if (!reply.getAvailable() || reply.getEtaSeconds() == null) {
            return EtaEstimate.noRobotFree();
        }
        String robotId = reply.getRobot() == null ? null : reply.getRobot().getRobotId();
        return EtaEstimate.available(reply.getEtaSeconds(), robotId);
    }
}
