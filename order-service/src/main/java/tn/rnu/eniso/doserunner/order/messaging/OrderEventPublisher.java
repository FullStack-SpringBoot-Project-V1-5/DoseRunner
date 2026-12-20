package tn.rnu.eniso.doserunner.order.messaging;

import jakarta.jms.BytesMessage;
import jakarta.jms.ConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;

import java.util.UUID;

@Component
public class OrderEventPublisher {

    public static final String DUPLICATE_ID_PREFIX = "order-event:";

    private final JmsTemplate template;

    public OrderEventPublisher(ConnectionFactory connectionFactory) {
        template = new JmsTemplate(connectionFactory);
        template.setPubSubDomain(true);
        template.setSessionTransacted(true);
        template.setExplicitQosEnabled(true);
        template.setDeliveryPersistent(true);
    }

    public void send(UUID eventId, String eventType, UUID orderId, String traceId, byte[] payload) {
        template.send(Addresses.EVENTS, session -> {
            BytesMessage message = session.createBytesMessage();
            message.writeBytes(payload);
            message.setStringProperty(MessageHeaders.EVENT_TYPE, eventType);
            message.setStringProperty(MessageHeaders.ORDER_ID, orderId.toString());
            if (traceId != null) {
                message.setStringProperty(MessageHeaders.TRACE_ID, traceId);
                message.setJMSCorrelationID(traceId);
            }
            message.setStringProperty("_AMQ_DUPL_ID", DUPLICATE_ID_PREFIX + eventId);
            return message;
        });
    }
}
