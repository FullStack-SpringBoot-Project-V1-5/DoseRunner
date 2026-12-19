package tn.rnu.eniso.doserunner.order.facade;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jms.JmsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.order.dao.OrderEventOutboxStore;

@Service
public class OrderEventRelay {

    public enum Result { IDLE, SENT, FAILED }

    private static final Logger log = LoggerFactory.getLogger(OrderEventRelay.class);

    private final OrderEventOutboxStore store;
    private final OrderEventPublicationFacade publication;

    public OrderEventRelay(OrderEventOutboxStore store, OrderEventPublicationFacade publication) {
        this.store = store;
        this.publication = publication;
    }

    @Transactional
    public Result relayNext() {
        var next = store.lockNext();
        if (next.isEmpty()) {
            return Result.IDLE;
        }
        var event = next.get();
        String previousTrace = MDC.get(TraceHeaders.MDC_TRACE_ID);
        if (event.traceId() != null) {
            MDC.put(TraceHeaders.MDC_TRACE_ID, event.traceId());
        }
        try {
            publication.publish(event);
            store.markSent(event.id());
            log.info("Published {} {} for order {} from the outbox", event.eventType(), event.eventId(),
                    event.orderId());
            return Result.SENT;
        } catch (JmsException error) {
            if (BrokerDuplicates.confirmed(error)) {
                store.markSent(event.id());
                log.info("Broker already holds {} {} for order {}", event.eventType(), event.eventId(),
                        event.orderId());
                return Result.SENT;
            }
            store.markFailed(event.id(), error.getMessage());
            log.warn("Could not publish {} {} for order {} (attempt {}), kept in the outbox for retry: {}",
                    event.eventType(), event.eventId(), event.orderId(), event.attempts() + 1, error.getMessage());
            return Result.FAILED;
        } finally {
            if (previousTrace == null) MDC.remove(TraceHeaders.MDC_TRACE_ID);
            else MDC.put(TraceHeaders.MDC_TRACE_ID, previousTrace);
        }
    }

    @Transactional(readOnly = true)
    public Backlog backlog() {
        var backlog = store.backlog();
        return new Backlog(backlog.pending(), backlog.oldestAge().toSeconds());
    }

    public record Backlog(long pending, long oldestPendingSeconds) {
    }
}
