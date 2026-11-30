package tn.rnu.eniso.doserunner.dispatch.pres;

import io.grpc.*;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import java.util.function.Supplier;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.grpc.*;
import tn.rnu.eniso.doserunner.dispatch.facade.DispatchFacade;

@Component
public class FleetGrpcService implements BindableService {
    private final DispatchFacade fleet;
    public FleetGrpcService(DispatchFacade fleet) { this.fleet = fleet; }
    @Override public ServerServiceDefinition bindService() {
        return ServerServiceDefinition.builder(FleetServiceDescriptors.SERVICE)
            .addMethod(FleetServiceDescriptors.GET_ETA, ServerCalls.asyncUnaryCall(
                (request, observer) -> respond(observer, () -> fleet.getEta(request))))
            .addMethod(FleetServiceDescriptors.RESERVE_ROBOT, ServerCalls.asyncUnaryCall(
                (request, observer) -> respond(observer, () -> fleet.reserve(request))))
            .build();
    }
    private <T> void respond(StreamObserver<T> observer, Supplier<T> call) {
        try {
            T reply = call.get();
            observer.onNext(reply);
            observer.onCompleted();
        } catch (IllegalArgumentException e) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
        } catch (IllegalStateException e) {
            observer.onError(Status.FAILED_PRECONDITION.withDescription(e.getMessage()).asRuntimeException());
        } catch (TransientDataAccessException | org.springframework.transaction.CannotCreateTransactionException e) {
            observer.onError(Status.UNAVAILABLE.withDescription("Fleet temporarily unavailable").asRuntimeException());
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(getClass()).error("Fleet RPC failed", e);
            observer.onError(Status.INTERNAL.withDescription("Fleet operation failed").asRuntimeException());
        }
    }
}
