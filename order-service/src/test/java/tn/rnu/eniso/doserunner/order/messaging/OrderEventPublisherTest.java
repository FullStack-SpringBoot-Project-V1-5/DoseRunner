package tn.rnu.eniso.doserunner.order.messaging;

import jakarta.jms.BytesMessage;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import jakarta.jms.Topic;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tn.rnu.eniso.doserunner.contracts.events.OrderPlaced;
import tn.rnu.eniso.doserunner.contracts.events.OrderValidated;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderEventPublisherTest {

    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00.123456Z");
    private static final DeliveryDestination CARDIO = new DeliveryDestination("CARDIO-2", "214", 12, 3);

    private final AvroMessageCodec codec = AvroMessageCodec.forContracts();
    private final OrderEventEncoder encoder = new OrderEventEncoder(codec);

    @Test
    void encodingAssignsOneStableEventIdCarriedInsideThePayload() {
        UUID orderId = UUID.randomUUID();

        OutboundEvent event = encoder.encode(new OrderValidatedNotice(orderId, "u-pharma", CARDIO, true, NOW));

        OrderValidated decoded = codec.decode(event.payload(), OrderValidated.class);
        assertThat(event.eventType()).isEqualTo("OrderValidated");
        assertThat(event.orderId()).isEqualTo(orderId);
        assertThat(decoded.getEventId()).isEqualTo(event.eventId().toString());
        assertThat(decoded.getDestination().getPoint().getX()).isEqualTo(12);
        assertThat(decoded.getOccurredAt()).isEqualTo(Instant.parse("2026-11-20T10:00:00.123Z"));
    }

    @Test
    void sendWritesTheStoredBytesWithHeadersAndABrokerDuplicateId() throws Exception {
        OutboundEvent event = encoder.encode(
                new OrderPlacedNotice(UUID.randomUUID(), "P-0042", "MORPH-10", 2, CARDIO, true, "u-nurse", NOW));
        ConnectionFactory factory = mock(ConnectionFactory.class);
        Connection connection = mock(Connection.class);
        Session session = mock(Session.class);
        BytesMessage message = mock(BytesMessage.class);
        MessageProducer producer = mock(MessageProducer.class);
        when(factory.createConnection()).thenReturn(connection);
        when(connection.createSession(anyBoolean(), anyInt())).thenReturn(session);
        when(session.createTopic(any())).thenReturn(mock(Topic.class));
        when(session.createBytesMessage()).thenReturn(message);
        when(session.createProducer(any())).thenReturn(producer);
        when(session.getTransacted()).thenReturn(true);

        new OrderEventPublisher(factory).send(event.eventId(), event.eventType(), event.orderId(), "trace-42",
                event.payload());

        ArgumentCaptor<byte[]> body = ArgumentCaptor.forClass(byte[].class);
        verify(message).writeBytes(body.capture());
        assertThat(codec.decode(body.getValue(), OrderPlaced.class).getEventId())
                .isEqualTo(event.eventId().toString());
        verify(message).setStringProperty(MessageHeaders.EVENT_TYPE, "OrderPlaced");
        verify(message).setStringProperty(MessageHeaders.ORDER_ID, event.orderId().toString());
        verify(message).setStringProperty(MessageHeaders.TRACE_ID, "trace-42");
        verify(message).setStringProperty("_AMQ_DUPL_ID", "order-event:" + event.eventId());
        verify(producer).send(any(jakarta.jms.Message.class), anyInt(), anyInt(), anyLong());
        verify(session).commit();
    }
}
