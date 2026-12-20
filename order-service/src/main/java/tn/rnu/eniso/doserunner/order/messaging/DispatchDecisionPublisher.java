package tn.rnu.eniso.doserunner.order.messaging;

import jakarta.jms.BytesMessage;
import jakarta.jms.ConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;

import java.util.UUID;

@Component
public class DispatchDecisionPublisher {

    public static final String EVENT_TYPE = "DispatchDecision";
    public static final String DUPLICATE_ID_PROPERTY = "_AMQ_DUPL_ID";

    private final ConnectionFactory connectionFactory;

    public DispatchDecisionPublisher(ConnectionFactory connectionFactory) {
        this.connectionFactory = connectionFactory;
    }

    public static String duplicateIdOf(UUID eventId) {
        return "order:dispatch-decision:" + eventId;
    }

    public void publish(byte[] payload, UUID eventId, UUID orderId, String traceId) {
        JmsTemplate template = new JmsTemplate(connectionFactory);
        template.setPubSubDomain(true);
        template.setSessionTransacted(true);
        template.setExplicitQosEnabled(true);
        template.setDeliveryPersistent(true);
        template.send(Addresses.EVENTS, session -> {
            BytesMessage message = session.createBytesMessage();
            message.writeBytes(payload);
            message.setStringProperty(MessageHeaders.EVENT_TYPE, EVENT_TYPE);
            message.setStringProperty(MessageHeaders.ORDER_ID, orderId.toString());
            message.setStringProperty(MessageHeaders.TRACE_ID, traceId);
            message.setJMSCorrelationID(traceId);
            message.setStringProperty(DUPLICATE_ID_PROPERTY, duplicateIdOf(eventId));
            return message;
        });
    }
}
