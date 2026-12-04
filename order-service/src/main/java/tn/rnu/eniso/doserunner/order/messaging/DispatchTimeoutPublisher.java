package tn.rnu.eniso.doserunner.order.messaging;

import jakarta.jms.ConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Component
public class DispatchTimeoutPublisher {
    private final ConnectionFactory connectionFactory;
    private final Clock clock;

    public DispatchTimeoutPublisher(ConnectionFactory connectionFactory, Clock clock) {
        this.connectionFactory = connectionFactory;
        this.clock = clock;
    }

    public void publish(byte[] payload, UUID eventId, UUID orderId, String traceId, Instant deadline) {
        // Per-send configuration keeps concurrent deadlines isolated from all other publication.
        JmsTemplate template = new JmsTemplate(connectionFactory);
        template.setPubSubDomain(true);
        template.setSessionTransacted(true);
        template.setExplicitQosEnabled(true);
        template.setDeliveryPersistent(true);
        template.send(Addresses.EVENTS, session -> {
            var message = session.createBytesMessage();
            message.writeBytes(payload);
            message.setStringProperty(MessageHeaders.EVENT_TYPE, "DispatchTimedOut");
            message.setStringProperty(MessageHeaders.ORDER_ID, orderId.toString());
            message.setStringProperty(MessageHeaders.TRACE_ID, traceId);
            message.setJMSCorrelationID(traceId);
            message.setStringProperty("_AMQ_DUPL_ID", "dispatch-timeout:" + eventId);
            template.setDeliveryDelay(Math.max(0, deadline.toEpochMilli() - clock.millis()));
            return message;
        });
    }
}
