package tn.rnu.eniso.doserunner.order.facade;

import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.order.dao.OrderEventOutboxStore;
import tn.rnu.eniso.doserunner.order.messaging.DeliveryConfirmedNotice;
import tn.rnu.eniso.doserunner.order.messaging.OrderEventEncoder;
import tn.rnu.eniso.doserunner.order.messaging.OrderPlacedNotice;
import tn.rnu.eniso.doserunner.order.messaging.OrderValidatedNotice;
import tn.rnu.eniso.doserunner.order.messaging.OutboundEvent;
import tn.rnu.eniso.doserunner.order.messaging.PickupConfirmedNotice;

@Service
public class OrderEventOutbox {

    private final OrderEventEncoder encoder;
    private final OrderEventOutboxStore store;

    public OrderEventOutbox(OrderEventEncoder encoder, OrderEventOutboxStore store) {
        this.encoder = encoder;
        this.store = store;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void stage(OrderPlacedNotice notice) {
        enqueue(encoder.encode(notice));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void stage(OrderValidatedNotice notice) {
        enqueue(encoder.encode(notice));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void stage(PickupConfirmedNotice notice) {
        enqueue(encoder.encode(notice));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void stage(DeliveryConfirmedNotice notice) {
        enqueue(encoder.encode(notice));
    }

    private void enqueue(OutboundEvent event) {
        store.enqueue(event.eventId(), event.eventType(), event.orderId(), MDC.get(TraceHeaders.MDC_TRACE_ID),
                event.payload());
    }
}
