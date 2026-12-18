package tn.rnu.eniso.doserunner.order.pres;

import jakarta.jms.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.AbortReason;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.RobotAssigned;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.order.facade.DispatchArbitrationFacade;
import tn.rnu.eniso.doserunner.order.facade.SagaFacade;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SagaEventListenerTest {

    private static final String ORDER = "0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c11";
    private static final String OTHER_ORDER = "0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c12";

    private final AvroJmsMessages messages = mock(AvroJmsMessages.class);
    private final SagaFacade saga = mock(SagaFacade.class);
    private final DispatchArbitrationFacade arbitration = mock(DispatchArbitrationFacade.class);
    private final SagaEventListener listener = new SagaEventListener(messages, saga, arbitration);

    @Test
    void aRobotAssignedWhoseHeadersMatchItsBodyReachesTheArbitration() throws Exception {
        RobotAssigned assigned = robotAssigned(ORDER);

        listener.onEvent(message(assigned, "RobotAssigned", ORDER));

        verify(arbitration).onRobotAssigned(assigned);
    }

    @Test
    void aDispatchTimedOutWhoseHeadersMatchItsBodyReachesTheArbitration() throws Exception {
        DispatchTimedOut timedOut = dispatchTimedOut(ORDER);

        listener.onEvent(message(timedOut, "DispatchTimedOut", ORDER));

        verify(arbitration).onDispatchTimedOut(timedOut);
    }

    @ParameterizedTest(name = "eventType={0}, orderId={1}")
    @CsvSource(nullValues = "NULL", value = {
            "NULL,             0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c11",
            "'',               0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c11",
            "DispatchTimedOut, 0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c11",
            "RobotAssigned,    NULL",
            "RobotAssigned,    ''",
            "RobotAssigned,    not-a-uuid",
            "RobotAssigned,    0B6D0C62-3F0E-4C34-9F5F-5B6F0F9A1C11",
            "RobotAssigned,    0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c12"})
    void aRobotAssignedWithMissingOrMismatchedHeadersIsRejectedBeforeAnyEffect(String eventType, String orderId)
            throws Exception {
        Message message = message(robotAssigned(ORDER), eventType, orderId);

        assertThatThrownBy(() -> listener.onEvent(message)).isInstanceOf(SagaEventRejectedException.class);

        verifyNoInteractions(arbitration, saga);
    }

    @ParameterizedTest(name = "eventType={0}, orderId={1}")
    @CsvSource(nullValues = "NULL", value = {
            "NULL,             0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c11",
            "RobotAssigned,    0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c11",
            "DispatchTimedOut, NULL",
            "DispatchTimedOut, 0b6d0c62-3f0e-4c34-9f5f-5b6f0f9a1c12"})
    void aDispatchTimedOutWithMissingOrMismatchedHeadersIsRejectedBeforeAnyEffect(String eventType, String orderId)
            throws Exception {
        Message message = message(dispatchTimedOut(ORDER), eventType, orderId);

        assertThatThrownBy(() -> listener.onEvent(message)).isInstanceOf(SagaEventRejectedException.class);

        verifyNoInteractions(arbitration, saga);
    }

    @Test
    void aPayloadWhoseOwnOrderDiffersFromTheHeaderIsRejected() throws Exception {
        Message message = message(robotAssigned(OTHER_ORDER), "RobotAssigned", ORDER);

        assertThatThrownBy(() -> listener.onEvent(message)).isInstanceOf(SagaEventRejectedException.class)
                .hasMessageContaining("does not match the payload orderId");

        verifyNoInteractions(arbitration, saga);
    }

    @Test
    void aMissionAbortedIsBoundToItsHeadersBeforeItReachesTheArbitration() throws Exception {
        MissionAborted aborted = missionAborted(ORDER);

        listener.onEvent(message(aborted, "MissionAborted", ORDER));
        verify(arbitration).onMissionAborted(aborted);

        Message mismatched = message(missionAborted(ORDER), "MissionAborted", OTHER_ORDER);
        assertThatThrownBy(() -> listener.onEvent(mismatched)).isInstanceOf(SagaEventRejectedException.class);
        Message noType = message(missionAborted(ORDER), null, ORDER);
        assertThatThrownBy(() -> listener.onEvent(noType)).isInstanceOf(SagaEventRejectedException.class);
        verifyNoMoreInteractions(arbitration);
        verifyNoInteractions(saga);
    }

    private Message message(org.apache.avro.specific.SpecificRecord body, String eventType, String orderId)
            throws Exception {
        Message message = mock(Message.class);
        when(messages.fromMessage(message)).thenReturn(body);
        when(message.getStringProperty(MessageHeaders.EVENT_TYPE)).thenReturn(eventType);
        when(message.getStringProperty(MessageHeaders.ORDER_ID)).thenReturn(orderId);
        when(message.getStringProperty(MessageHeaders.TRACE_ID)).thenReturn("listener-test");
        return message;
    }

    private static RobotAssigned robotAssigned(String orderId) {
        return RobotAssigned.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(Instant.EPOCH)
                .setOrderId(orderId).setRobotId("R-01").setMissionId(UUID.randomUUID().toString()).setEtaSeconds(30)
                .setPath(List.of(new GridPoint(0, 0))).build();
    }

    private static MissionAborted missionAborted(String orderId) {
        return MissionAborted.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(Instant.EPOCH)
                .setOrderId(orderId).setRobotId("R-01").setMissionId(UUID.randomUUID().toString())
                .setReason(AbortReason.LOW_BATTERY).build();
    }

    private static DispatchTimedOut dispatchTimedOut(String orderId) {
        return DispatchTimedOut.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(Instant.EPOCH)
                .setOrderId(orderId).build();
    }
}
