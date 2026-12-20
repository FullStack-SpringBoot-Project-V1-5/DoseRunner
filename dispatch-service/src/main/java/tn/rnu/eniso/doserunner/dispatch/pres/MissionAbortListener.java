package tn.rnu.eniso.doserunner.dispatch.pres;

import jakarta.jms.Message;
import jakarta.jms.JMSException;
import org.springframework.stereotype.Component;
import org.springframework.jms.annotation.JmsListener;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.dispatch.facade.MissionAbortFacade;

@Component
public class MissionAbortListener {
    private final AvroJmsMessages messages;
    private final MissionAbortFacade facade;
    public MissionAbortListener(AvroJmsMessages messages, MissionAbortFacade facade) { this.messages = messages; this.facade = facade; }
    @JmsListener(destination = Addresses.EVENTS + "::" + Addresses.QUEUE_DISPATCH_SERVICE,
        selector = "eventType = 'MissionAborted'", containerFactory = "dispatchListenerFactory")
    public void onMessage(Message message) throws JMSException {
        var event = messages.fromMessage(message, MissionAborted.class);
        if (!"MissionAborted".equals(message.getStringProperty(MessageHeaders.EVENT_TYPE))
            || !event.getOrderId().equals(message.getStringProperty(MessageHeaders.ORDER_ID)))
            throw new IllegalArgumentException("Conflicting abort metadata");
        facade.process(event, message.getStringProperty(MessageHeaders.TRACE_ID));
    }
}
