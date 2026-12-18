package tn.rnu.eniso.doserunner.dispatch;

import jakarta.jms.Message;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.dispatch.facade.DispatchDecisionFacade;
import tn.rnu.eniso.doserunner.dispatch.pres.DispatchDecisionListener;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DispatchDecisionListenerTest {
    @Test void checksOrderBindingAndRestoresTraceContextOnSuccessAndFailure() throws Exception {
        tn.rnu.eniso.doserunner.contracts.AvroTrust.install();
        var messages = mock(AvroJmsMessages.class);
        var facade = mock(DispatchDecisionFacade.class);
        var listener = new DispatchDecisionListener(messages, facade);
        var incoming = mock(Message.class);
        var event = DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString())
            .setOrderId(UUID.randomUUID().toString()).setCausationEventId(UUID.randomUUID().toString())
            .setOccurredAt(Instant.EPOCH).build();
        when(messages.fromMessage(incoming, DispatchDecision.class)).thenReturn(event);
        when(incoming.getStringProperty(MessageHeaders.TRACE_ID)).thenReturn("decision-trace");
        MDC.setContextMap(Map.of("original", "value"));
        try {
            doAnswer(call -> {
                assertThat(MDC.get(MessageHeaders.TRACE_ID)).isEqualTo("decision-trace");
                return null;
            }).when(facade).process(event);
            listener.onMessage(incoming);
            assertThat(MDC.getCopyOfContextMap()).containsExactlyEntriesOf(Map.of("original", "value"));
            doThrow(new IllegalArgumentException("conflict")).when(facade).process(event);
            assertThatThrownBy(() -> listener.onMessage(incoming)).hasMessage("conflict");
            assertThat(MDC.getCopyOfContextMap()).containsExactlyEntriesOf(Map.of("original", "value"));
            when(incoming.getStringProperty(MessageHeaders.ORDER_ID)).thenReturn("different-order");
            assertThatThrownBy(() -> listener.onMessage(incoming)).hasMessageContaining("metadata");
            verify(facade, times(2)).process(event);
        } finally { MDC.clear(); }
    }
}
