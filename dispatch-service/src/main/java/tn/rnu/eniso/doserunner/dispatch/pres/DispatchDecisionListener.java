package tn.rnu.eniso.doserunner.dispatch.pres;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import org.slf4j.MDC;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.dispatch.facade.DispatchDecisionFacade;

@Component
public class DispatchDecisionListener {
    private final AvroJmsMessages messages;
    private final DispatchDecisionFacade facade;

    public DispatchDecisionListener(AvroJmsMessages messages, DispatchDecisionFacade facade) {
        this.messages = messages;
        this.facade = facade;
    }

    @JmsListener(destination = Addresses.EVENTS + "::" + Addresses.QUEUE_DISPATCH_SERVICE,
        selector = "eventType = 'DispatchDecision'", containerFactory = "dispatchListenerFactory")
    public void onMessage(Message message) throws JMSException {
        var previous = MDC.getCopyOfContextMap();
        try {
            var event = messages.fromMessage(message, DispatchDecision.class);
            String order = message.getStringProperty(MessageHeaders.ORDER_ID);
            if (order != null && !order.equals(event.getOrderId()))
                throw new IllegalArgumentException("Conflicting orderId metadata");
            String trace = message.getStringProperty(MessageHeaders.TRACE_ID);
            if (trace != null && !trace.isBlank()) MDC.put(MessageHeaders.TRACE_ID, trace);
            MDC.put(MessageHeaders.ORDER_ID, event.getOrderId());
            facade.process(event);
        } finally {
            if (previous == null) MDC.clear(); else MDC.setContextMap(previous);
        }
    }
}
