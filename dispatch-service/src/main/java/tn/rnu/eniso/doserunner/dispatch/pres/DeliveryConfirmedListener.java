package tn.rnu.eniso.doserunner.dispatch.pres;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import org.slf4j.MDC;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.dispatch.facade.MissionCompletionFacade;

@Component
public class DeliveryConfirmedListener {
    private final AvroJmsMessages messages;
    private final MissionCompletionFacade facade;

    public DeliveryConfirmedListener(AvroJmsMessages messages, MissionCompletionFacade facade) {
        this.messages = messages; this.facade = facade;
    }

    @JmsListener(destination = Addresses.EVENTS + "::" + Addresses.QUEUE_DISPATCH_SERVICE,
        selector = "eventType = 'DeliveryConfirmed'", containerFactory = "dispatchListenerFactory")
    public void onMessage(Message message) throws JMSException {
        var previous = MDC.getCopyOfContextMap();
        try {
            var event = messages.fromMessage(message, DeliveryConfirmed.class);
            if (!event.getOrderId().equals(message.getStringProperty(MessageHeaders.ORDER_ID)))
                throw new IllegalArgumentException("Conflicting delivery metadata");
            String trace = message.getStringProperty(MessageHeaders.TRACE_ID);
            if (trace != null) MDC.put(TraceHeaders.MDC_TRACE_ID, trace);
            MDC.put(MessageHeaders.ORDER_ID, event.getOrderId());
            facade.process(event);
        } finally {
            if (previous == null) MDC.clear(); else MDC.setContextMap(previous);
        }
    }
}
