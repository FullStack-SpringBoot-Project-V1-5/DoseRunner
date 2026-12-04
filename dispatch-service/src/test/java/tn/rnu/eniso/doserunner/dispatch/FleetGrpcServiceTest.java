package tn.rnu.eniso.doserunner.dispatch;

import io.grpc.*;
import io.grpc.stub.ClientCalls;
import io.grpc.netty.shaded.io.grpc.netty.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.grpc.*;
import tn.rnu.eniso.doserunner.contracts.common.*;
import tn.rnu.eniso.doserunner.dispatch.facade.DispatchFacade;
import tn.rnu.eniso.doserunner.dispatch.pres.FleetGrpcService;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FleetGrpcServiceTest {
    @Test void mapsTransientFailuresToUnavailable() throws Exception {
        check(new org.springframework.dao.TransientDataAccessResourceException("private DB detail"), Status.Code.UNAVAILABLE);
    }
    @Test void mapsConnectionFailuresToUnavailable() throws Exception {
        check(new org.springframework.transaction.CannotCreateTransactionException("private DB detail"), Status.Code.UNAVAILABLE);
    }
    @Test void mapsUnexpectedFailuresToInternalWithoutLeakingDetails() throws Exception {
        check(new NullPointerException("private DB detail"), Status.Code.INTERNAL);
    }
    private void check(RuntimeException failure, Status.Code expected) throws Exception {
        var fleet = mock(DispatchFacade.class);
        when(fleet.getEta(any())).thenThrow(failure);
        var server = NettyServerBuilder.forPort(0).addService(new FleetGrpcService(fleet)).build().start();
        var channel = NettyChannelBuilder.forAddress("localhost", server.getPort()).usePlaintext().build();
        try {
            assertThatThrownBy(() -> ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.GET_ETA,
                CallOptions.DEFAULT.withDeadlineAfter(5, TimeUnit.SECONDS),
                new EtaRequest(new OrderRef("order"), new Location("WARD", null, new GridPoint(0,0)), false)))
                .isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(expected);
                    assertThat(e.getMessage()).doesNotContain("private DB detail");
                });
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
