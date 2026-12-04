package tn.rnu.eniso.doserunner.order.facade;

import org.apache.activemq.artemis.api.core.ActiveMQDuplicateIdException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.JmsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.order.dao.DispatchDecisionStore;

@Service
public class DispatchDecisionRelay {

    private static final Logger log = LoggerFactory.getLogger(DispatchDecisionRelay.class);

    private final DispatchDecisionStore store;
    private final DispatchDecisionPublicationFacade publication;

    public DispatchDecisionRelay(DispatchDecisionStore store, DispatchDecisionPublicationFacade publication) {
        this.store = store;
        this.publication = publication;
    }

    @Transactional
    public boolean relayNext() {
        var pending = store.lockNext();
        if (pending.isEmpty()) {
            return false;
        }
        var decision = pending.orElseThrow();
        try {
            publication.publish(decision.payload(), decision.eventId(), decision.orderId(), decision.traceId());
        } catch (JmsException error) {
            if (!brokerAlreadyHasIt(error)) {
                throw error;
            }
            log.info("DispatchDecision {} for order {} was already on the broker", decision.eventId(),
                    decision.orderId());
        }
        store.markSent(decision.eventId());
        log.info("DispatchDecision {} {} published for order {}", decision.eventId(), decision.outcome(),
                decision.orderId());
        return true;
    }

    private static boolean brokerAlreadyHasIt(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ActiveMQDuplicateIdException) {
                return true;
            }
        }
        return false;
    }
}
