package tn.rnu.eniso.doserunner.order.pres;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import org.apache.avro.specific.SpecificRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.PickupConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.RobotAssigned;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.order.config.MessagingConfig;
import tn.rnu.eniso.doserunner.order.facade.DispatchArbitrationFacade;
import tn.rnu.eniso.doserunner.order.facade.SagaFacade;

import java.util.Map;

@Component
public class SagaEventListener {

    public static final String ORDER_SERVICE_QUEUE = Addresses.EVENTS + "::" + Addresses.QUEUE_ORDER_SERVICE;

    private static final Logger log = LoggerFactory.getLogger(SagaEventListener.class);

    private final AvroJmsMessages messages;
    private final SagaFacade sagaFacade;
    private final DispatchArbitrationFacade arbitrationFacade;

    public SagaEventListener(AvroJmsMessages messages, SagaFacade sagaFacade,
                             DispatchArbitrationFacade arbitrationFacade) {
        this.messages = messages;
        this.sagaFacade = sagaFacade;
        this.arbitrationFacade = arbitrationFacade;
    }

    @JmsListener(destination = ORDER_SERVICE_QUEUE, containerFactory = MessagingConfig.SAGA_LISTENER_FACTORY)
    public void onEvent(Message message) throws JMSException {
        Map<String, String> previousContext = MDC.getCopyOfContextMap();
        try {
            putIfPresent(TraceHeaders.MDC_TRACE_ID, message.getStringProperty(MessageHeaders.TRACE_ID));
            putIfPresent(MessageHeaders.ORDER_ID, message.getStringProperty(MessageHeaders.ORDER_ID));
            dispatch(messages.fromMessage(message));
        } finally {
            if (previousContext == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previousContext);
            }
        }
    }

    private void dispatch(SpecificRecord event) {
        switch (event) {
            case RobotAssigned assigned -> arbitrationFacade.onRobotAssigned(assigned);
            case PickupConfirmed pickup -> sagaFacade.onPickupConfirmed(pickup);
            case DeliveryConfirmed delivery -> sagaFacade.onDeliveryConfirmed(delivery);
            case MissionAborted aborted -> sagaFacade.onMissionAborted(aborted);
            case DispatchTimedOut timedOut -> arbitrationFacade.onDispatchTimedOut(timedOut);
            default -> log.debug("{} is not a saga step for order-service, acknowledged",
                    event.getSchema().getName());
        }
    }

    private static void putIfPresent(String key, String value) {
        if (value != null && !value.isBlank()) {
            MDC.put(key, value);
        }
    }
}
