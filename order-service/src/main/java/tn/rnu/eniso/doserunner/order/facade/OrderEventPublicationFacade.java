package tn.rnu.eniso.doserunner.order.facade;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.order.dao.OrderEventOutboxStore;
import tn.rnu.eniso.doserunner.order.messaging.OrderEventPublisher;

@Service
public class OrderEventPublicationFacade {

    private final OrderEventPublisher publisher;

    public OrderEventPublicationFacade(OrderEventPublisher publisher) {
        this.publisher = publisher;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void publish(OrderEventOutboxStore.Pending event) {
        publisher.send(event.eventId(), event.eventType(), event.orderId(), event.traceId(), event.payload());
    }
}
