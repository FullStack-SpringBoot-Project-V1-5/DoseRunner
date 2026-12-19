package tn.rnu.eniso.doserunner.custody.pres;

import jakarta.jms.BytesMessage;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import org.apache.avro.specific.SpecificRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.custody.config.CustodyMessagingConfig;
import tn.rnu.eniso.doserunner.custody.facade.CustodyEventFacade;

@Component
public class CustodyEventListener {

    public static final String QUEUE = Addresses.EVENTS + "::" + Addresses.QUEUE_CUSTODY_SERVICE;

    private static final Logger log = LoggerFactory.getLogger(CustodyEventListener.class);

    private final AvroMessageCodec codec;
    private final CustodyEventFacade facade;

    public CustodyEventListener(AvroMessageCodec codec, CustodyEventFacade facade) {
        this.codec = codec;
        this.facade = facade;
    }

    @JmsListener(destination = QUEUE, containerFactory = CustodyMessagingConfig.LISTENER_FACTORY)
    public void onMessage(Message message) throws JMSException {
        var previous = MDC.getCopyOfContextMap();
        try {
            putIfPresent(TraceHeaders.MDC_TRACE_ID, message.getStringProperty(MessageHeaders.TRACE_ID));
            putIfPresent(MessageHeaders.ORDER_ID, message.getStringProperty(MessageHeaders.ORDER_ID));
            if (!(message instanceof BytesMessage bytes)) {
                throw new IllegalArgumentException("Expected an Avro BytesMessage on " + QUEUE);
            }
            bytes.reset();
            byte[] payload = new byte[Math.toIntExact(bytes.getBodyLength())];
            bytes.readBytes(payload);
            SpecificRecord event = codec.decode(payload);
            String orderHeader = message.getStringProperty(MessageHeaders.ORDER_ID);
            Object payloadOrder = event.getSchema().getField("orderId") == null ? null
                    : event.get(event.getSchema().getField("orderId").pos());
            if (orderHeader != null && payloadOrder != null && !orderHeader.equals(payloadOrder.toString())) {
                throw new IllegalArgumentException("orderId header does not match the " + event.getSchema().getName()
                        + " payload");
            }
            facade.onEvent(event, payload).ifPresent(link -> log.info("Custody link #{} {} signed for order {}",
                    link.seq(), link.type(), payloadOrder));
        } finally {
            if (previous == null) MDC.clear(); else MDC.setContextMap(previous);
        }
    }

    private static void putIfPresent(String key, String value) {
        if (value != null && !value.isBlank()) MDC.put(key, value);
    }
}
