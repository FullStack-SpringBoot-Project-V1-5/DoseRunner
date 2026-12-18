package tn.rnu.eniso.doserunner.order.facade;

import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.order.dao.DispatchTimeoutStore;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

@Service
public class DispatchTimeoutIntentFacade {
    private final DispatchTimeoutStore store;
    private final AvroMessageCodec codec;
    private final Duration delay;

    public DispatchTimeoutIntentFacade(DispatchTimeoutStore store, AvroMessageCodec codec,
            @Value("${doserunner.order.dispatch-timeout.delay:PT120S}") Duration delay) {
        if (delay.isNegative() || delay.isZero() || delay.toMillis() == 0 || delay.getNano() % 1_000_000 != 0) {
            throw new IllegalArgumentException("Dispatch timeout delay must be positive whole milliseconds");
        }
        this.store = store;
        this.codec = codec;
        this.delay = delay;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID orderId, Instant occurredAt) {
        schedule(orderId, 0, occurredAt);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordReplacement(UUID orderId, int attempt, Instant openedAt) {
        if (attempt < 1) {
            throw new IllegalArgumentException("A replacement attempt starts at 1, got " + attempt);
        }
        schedule(orderId, attempt, openedAt);
    }

    private void schedule(UUID orderId, int attempt, Instant occurredAt) {
        Objects.requireNonNull(orderId, "orderId");
        Instant openedAt = Objects.requireNonNull(occurredAt, "occurredAt").truncatedTo(ChronoUnit.MILLIS);
        Instant deadline = openedAt.plus(delay);
        UUID eventId = UUID.randomUUID();
        String traceId = MDC.get(TraceHeaders.MDC_TRACE_ID);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString();
        }
        DispatchTimedOut event = DispatchTimedOut.newBuilder().setEventId(eventId.toString())
                .setOrderId(orderId.toString()).setOccurredAt(deadline).build();
        if (!store.record(orderId, attempt, eventId, openedAt, deadline, traceId, codec.encode(event))) {
            throw new IllegalStateException("Conflicting timeout of attempt " + attempt + " for order " + orderId);
        }
    }
}
