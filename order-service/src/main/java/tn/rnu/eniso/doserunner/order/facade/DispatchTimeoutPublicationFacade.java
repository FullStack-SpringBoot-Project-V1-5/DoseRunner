package tn.rnu.eniso.doserunner.order.facade;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.order.messaging.DispatchTimeoutPublisher;

import java.time.Instant;
import java.util.UUID;

@Service
public class DispatchTimeoutPublicationFacade {
    private final DispatchTimeoutPublisher publisher;

    public DispatchTimeoutPublicationFacade(DispatchTimeoutPublisher publisher) {
        this.publisher = publisher;
    }

    // Suspend DB synchronization so JmsTemplate commits locally before the outbox can be marked sent.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void publish(byte[] payload, UUID eventId, UUID orderId, String traceId, Instant deadline) {
        publisher.publish(payload, eventId, orderId, traceId, deadline);
    }
}
