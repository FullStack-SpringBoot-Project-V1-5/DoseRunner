package tn.rnu.eniso.doserunner.order.facade;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.order.dao.DispatchTimeoutStore;

@Service
public class DispatchTimeoutRelay {
    private final DispatchTimeoutStore store;
    private final DispatchTimeoutPublicationFacade publisher;

    public DispatchTimeoutRelay(DispatchTimeoutStore store, DispatchTimeoutPublicationFacade publisher) {
        this.store = store;
        this.publisher = publisher;
    }

    @Transactional
    public boolean relayNext() {
        var pending = store.lockNext();
        if (pending.isEmpty()) {
            return false;
        }
        var intent = pending.orElseThrow();
        try {
            publisher.publish(intent.payload(), intent.eventId(), intent.orderId(), intent.traceId(), intent.deadline());
        } catch (org.springframework.jms.JmsException error) {
            if (!brokerConfirmedDuplicate(error)) {
                throw error;
            }
        }
        // shortcut: DB and JMS commit separately; consumers must deduplicate after broker cache expiry.
        store.markSent(intent.orderId());
        return true;
    }

    private static boolean brokerConfirmedDuplicate(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.apache.activemq.artemis.api.core.ActiveMQDuplicateIdException) {
                return true;
            }
        }
        return false;
    }
}
