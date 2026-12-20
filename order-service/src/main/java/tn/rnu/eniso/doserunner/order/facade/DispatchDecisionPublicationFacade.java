package tn.rnu.eniso.doserunner.order.facade;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.order.messaging.DispatchDecisionPublisher;

import java.util.UUID;

@Service
public class DispatchDecisionPublicationFacade {

    private final DispatchDecisionPublisher publisher;

    public DispatchDecisionPublicationFacade(DispatchDecisionPublisher publisher) {
        this.publisher = publisher;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void publish(byte[] payload, UUID eventId, UUID orderId, String traceId) {
        publisher.publish(payload, eventId, orderId, traceId);
    }
}
