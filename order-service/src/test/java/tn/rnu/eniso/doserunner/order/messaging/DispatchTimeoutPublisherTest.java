package tn.rnu.eniso.doserunner.order.messaging;

import jakarta.jms.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DispatchTimeoutPublisherTest {
    private final ConnectionFactory factory = mock(ConnectionFactory.class);
    private final Connection connection = mock(Connection.class);
    private final Session session = mock(Session.class);
    private final Topic topic = mock(Topic.class);
    private final MessageProducer producer = mock(MessageProducer.class);
    private final BytesMessage message = mock(BytesMessage.class);
    private final Instant now = Instant.parse("2026-11-30T12:00:00Z");
    private final DispatchTimeoutPublisher publisher = new DispatchTimeoutPublisher(factory, Clock.fixed(now, ZoneOffset.UTC));

    @BeforeEach
    void connect() throws Exception {
        when(factory.createConnection()).thenReturn(connection);
        when(connection.createSession(true, Session.AUTO_ACKNOWLEDGE)).thenReturn(session);
        when(session.createTopic("doserunner.events")).thenReturn(topic);
        when(session.createProducer(topic)).thenReturn(producer);
        when(session.createBytesMessage()).thenReturn(message);
        when(session.getTransacted()).thenReturn(true);
    }

    @Test
    void usesJms2DelayPersistentDeliveryAndALocalCommit() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        publisher.publish(new byte[]{1, 2}, eventId, orderId, "trace", now.plusSeconds(120));
        verify(producer).setDeliveryDelay(120_000);
        verify(producer).send(message, DeliveryMode.PERSISTENT, Message.DEFAULT_PRIORITY, Message.DEFAULT_TIME_TO_LIVE);
        verify(message).writeBytes(new byte[]{1, 2});
        verify(message).setJMSCorrelationID("trace");
        verify(message).setStringProperty("_AMQ_DUPL_ID", "dispatch-timeout:" + eventId);
        verify(message).setStringProperty("orderId", orderId.toString());
        verify(session).commit();
    }

    @Test
    void overdueTimeoutsHaveZeroDeliveryDelay() throws Exception {
        publisher.publish(new byte[]{1}, UUID.randomUUID(), UUID.randomUUID(), "trace", now.minusSeconds(10));
        verify(producer).setDeliveryDelay(0);
        verify(session).commit();
    }

    @Test
    void publicationFailureClosesTheUncommittedSessionAndPropagates() throws Exception {
        doThrow(new JMSException("send failed")).when(producer)
                .send(any(Message.class), anyInt(), anyInt(), anyLong());
        assertThatThrownBy(() -> publisher.publish(new byte[]{1}, UUID.randomUUID(), UUID.randomUUID(), "trace", now))
                .isInstanceOf(org.springframework.jms.JmsException.class);
        verify(session).close();
        verify(session, never()).commit();
    }

    @Test
    void recalculatesDelayAfterSlowConnectionSetup() throws Exception {
        Clock time = mock(Clock.class);
        when(time.millis()).thenReturn(now.plusSeconds(121).toEpochMilli());
        new DispatchTimeoutPublisher(factory, time).publish(new byte[]{1}, UUID.randomUUID(),
                UUID.randomUUID(), "trace", now.plusSeconds(120));
        var calls = inOrder(connection, time, producer);
        calls.verify(connection).createSession(true, Session.AUTO_ACKNOWLEDGE);
        calls.verify(time).millis();
        calls.verify(producer).setDeliveryDelay(0);
    }
}
