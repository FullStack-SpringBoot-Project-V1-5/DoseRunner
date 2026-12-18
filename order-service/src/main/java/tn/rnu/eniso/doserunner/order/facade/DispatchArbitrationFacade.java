package tn.rnu.eniso.doserunner.order.facade;

import org.apache.avro.specific.SpecificRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.RobotAssigned;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.order.bo.AbortVerdict;
import tn.rnu.eniso.doserunner.order.bo.AssignmentCandidate;
import tn.rnu.eniso.doserunner.order.bo.DispatchAttempts;
import tn.rnu.eniso.doserunner.order.bo.DispatchArbitrationBO;
import tn.rnu.eniso.doserunner.order.bo.DispatchVerdict;
import tn.rnu.eniso.doserunner.order.bo.StockBO;
import tn.rnu.eniso.doserunner.order.bo.StockEffect;
import tn.rnu.eniso.doserunner.order.dao.DispatchDecisionStore;
import tn.rnu.eniso.doserunner.order.dao.DispatchRace;
import tn.rnu.eniso.doserunner.order.dao.DispatchRaceStore;
import tn.rnu.eniso.doserunner.order.dao.DispatchTimeoutStore;
import tn.rnu.eniso.doserunner.order.dao.InboxResult;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderRepository;
import tn.rnu.eniso.doserunner.order.dao.ProcessedEventStore;
import tn.rnu.eniso.doserunner.order.dao.StockItemEntity;
import tn.rnu.eniso.doserunner.order.dao.StockItemRepository;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.NotFoundException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

@Service
public class DispatchArbitrationFacade {

    private static final Logger log = LoggerFactory.getLogger(DispatchArbitrationFacade.class);

    private static final String ROBOT_ASSIGNED = "RobotAssigned";
    private static final String DISPATCH_TIMED_OUT = "DispatchTimedOut";
    private static final String MISSION_ABORTED = "MissionAborted";
    private static final String EVENT_ID_EXCLUDED_FROM_CONTENT = "";

    private final MedicationOrderRepository orders;
    private final StockItemRepository stockItems;
    private final ProcessedEventStore processedEvents;
    private final DispatchRaceStore races;
    private final DispatchDecisionStore decisions;
    private final DispatchTimeoutStore timeouts;
    private final DispatchTimeoutIntentFacade timeoutIntents;
    private final DispatchArbitrationBO arbitration;
    private final StockBO stockBO;
    private final AvroMessageCodec codec;
    private final Clock clock;

    public DispatchArbitrationFacade(MedicationOrderRepository orders, StockItemRepository stockItems,
                                     ProcessedEventStore processedEvents, DispatchRaceStore races,
                                     DispatchDecisionStore decisions, DispatchTimeoutStore timeouts,
                                     DispatchTimeoutIntentFacade timeoutIntents, DispatchArbitrationBO arbitration, StockBO stockBO, AvroMessageCodec codec,
                                     Clock clock) {
        this.orders = orders;
        this.stockItems = stockItems;
        this.processedEvents = processedEvents;
        this.races = races;
        this.decisions = decisions;
        this.timeouts = timeouts;
        this.timeoutIntents = timeoutIntents;
        this.arbitration = arbitration;
        this.stockBO = stockBO;
        this.codec = codec;
        this.clock = clock;
    }

    @Transactional
    public SagaOutcome onRobotAssigned(RobotAssigned event) {
        UUID eventId = SagaEventIds.canonical(ROBOT_ASSIGNED, "eventId", event.getEventId());
        UUID orderId = SagaEventIds.canonical(ROBOT_ASSIGNED, "orderId", event.getOrderId());
        SagaEventIds.canonical(ROBOT_ASSIGNED, "missionId", event.getMissionId());
        MedicationOrderEntity order = lock(orderId);
        Instant now = clock.instant();
        byte[] fingerprint = fingerprintOf(event);
        AssignmentCandidate candidate = new AssignmentCandidate(event.getRobotId(), event.getMissionId(),
                event.getEtaSeconds(), semanticFingerprintOf(event));
        InboxResult inbox = processedEvents.record(eventId, ROBOT_ASSIGNED, orderId, fingerprint, now);
        if (inbox != InboxResult.FIRST_SEEN) {
            return duplicate(ROBOT_ASSIGNED, eventId, orderId, inbox);
        }
        DispatchAttempts attempts = attemptsOf(orderId);
        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, attempts, candidate, now);
        return settle(ROBOT_ASSIGNED, eventId, order, attempts, attempts.current(), verdict,
                new Candidate(event.getMissionId(), event.getRobotId(), fingerprint, candidate.semanticFingerprint()),
                now);
    }

    @Transactional
    public SagaOutcome onDispatchTimedOut(DispatchTimedOut event) {
        UUID eventId = SagaEventIds.canonical(DISPATCH_TIMED_OUT, "eventId", event.getEventId());
        UUID orderId = SagaEventIds.canonical(DISPATCH_TIMED_OUT, "orderId", event.getOrderId());
        MedicationOrderEntity order = lock(orderId);
        DispatchTimeoutStore.Intent intent = requireScheduledIntent(order, eventId, event.getOccurredAt());
        Instant now = clock.instant();
        InboxResult inbox = processedEvents.record(eventId, DISPATCH_TIMED_OUT, orderId, fingerprintOf(event), now);
        if (inbox != InboxResult.FIRST_SEEN) {
            return duplicate(DISPATCH_TIMED_OUT, eventId, orderId, inbox);
        }
        DispatchAttempts attempts = attemptsOf(orderId);
        DispatchVerdict verdict = arbitration.arbitrateTimeout(order, attempts, intent.attempt(), now);
        return settle(DISPATCH_TIMED_OUT, eventId, order, attempts, intent.attempt(), verdict, Candidate.NONE, now);
    }

    @Transactional
    public SagaOutcome onMissionAborted(MissionAborted event) {
        UUID eventId = SagaEventIds.canonical(MISSION_ABORTED, "eventId", event.getEventId());
        UUID orderId = SagaEventIds.canonical(MISSION_ABORTED, "orderId", event.getOrderId());
        MedicationOrderEntity order = lock(orderId);
        Instant now = clock.instant();
        InboxResult inbox = processedEvents.record(eventId, MISSION_ABORTED, orderId, fingerprintOf(event), now);
        if (inbox != InboxResult.FIRST_SEEN) {
            return duplicate(MISSION_ABORTED, eventId, orderId, inbox);
        }
        AbortVerdict verdict = arbitration.arbitrateAbort(order, attemptsOf(orderId), event.getMissionId(),
                event.getRobotId(), event.getReason().name(), now);
        if (!verdict.step().applied()) {
            log.info("{} {} ignored for order {}: {}", MISSION_ABORTED, eventId, orderId,
                    verdict.step().ignoredBecause());
            return SagaOutcome.IGNORED;
        }
        applyStockEffect(order, verdict.step().stockEffect());
        verdict.abortedAttempt().ifPresent(attempt -> races.markAborted(orderId, attempt, eventId, now));
        verdict.openedAttempt().ifPresent(attempt -> timeoutIntents.recordReplacement(orderId, attempt, now));
        log.info("{} {} applied: mission {} ({}) of order {} stopped, order is {}{}", MISSION_ABORTED, eventId,
                event.getMissionId(), event.getReason(), orderId, order.getStatus(),
                verdict.openedAttempt().isPresent() ? ", replacement attempt " + verdict.openedAttempt().getAsInt()
                        + " opened" : "");
        return SagaOutcome.APPLIED;
    }

    private SagaOutcome settle(String eventType, UUID causeEventId, MedicationOrderEntity order,
                               DispatchAttempts attempts, int attempt, DispatchVerdict verdict, Candidate candidate,
                               Instant now) {
        applyStockEffect(order, verdict.step().stockEffect());
        Optional<UUID> decisionId = reply(causeEventId, order.getId(), attempts, verdict, candidate, now);
        if (verdict.decidesTheRace()) {
            boolean accepted = verdict.winner() == DispatchRace.Winner.ACCEPTED;
            races.record(new DispatchRace(order.getId(), attempt, verdict.winner(), causeEventId,
                    accepted ? candidate.missionId() : null, accepted ? candidate.robotId() : null,
                    accepted ? candidate.fingerprint() : null, accepted ? candidate.semanticFingerprint() : null,
                    decisionId.orElseThrow(), now, null, null));
        }
        log.info("{} {} for order {} (attempt {}): {}, order is {}, reply {}", eventType, causeEventId, order.getId(),
                attempt, verdict.step().applied() ? "applied" : verdict.step().ignoredBecause(), order.getStatus(),
                verdict.reply());
        return verdict.step().applied() ? SagaOutcome.APPLIED : SagaOutcome.IGNORED;
    }

    private Optional<UUID> reply(UUID causeEventId, UUID orderId, DispatchAttempts attempts,
                                 DispatchVerdict verdict, Candidate candidate, Instant now) {
        return switch (verdict.reply()) {
            case NONE -> Optional.empty();
            case REUSE_ACCEPTANCE -> {
                UUID original = attempts.currentRace().orElseThrow().decisionEventId();
                decisions.rearm(original);
                yield Optional.of(original);
            }
            case ACCEPTED -> Optional.of(decide(causeEventId, orderId, DispatchDecisionOutcome.ACCEPTED,
                    candidate, null, now));
            case REJECTED -> Optional.of(decide(causeEventId, orderId, DispatchDecisionOutcome.REJECTED,
                    candidate, verdict.rejectionReason(), now));
            case TIMED_OUT -> Optional.of(decide(causeEventId, orderId, DispatchDecisionOutcome.TIMED_OUT,
                    Candidate.NONE, DispatchArbitrationBO.DISPATCH_TIMEOUT, now));
        };
    }

    private UUID decide(UUID causeEventId, UUID orderId, DispatchDecisionOutcome outcome, Candidate candidate,
                        String reason, Instant now) {
        UUID decisionId = UUID.randomUUID();
        DispatchDecision decision = DispatchDecision.newBuilder()
                .setEventId(decisionId.toString())
                .setOccurredAt(now.truncatedTo(ChronoUnit.MILLIS))
                .setOrderId(orderId.toString())
                .setCausationEventId(causeEventId.toString())
                .setOutcome(outcome)
                .setMissionId(candidate.missionId())
                .setRobotId(candidate.robotId())
                .setReason(reason)
                .build();
        decisions.record(decisionId, orderId, causeEventId, outcome.name(), currentTraceId(), codec.encode(decision),
                now);
        return decisionId;
    }

    private SagaOutcome duplicate(String eventType, UUID eventId, UUID orderId, InboxResult inbox) {
        switch (inbox) {
            case CONFLICTING_DUPLICATE -> throw new SagaEventRejectedException(eventType, orderId,
                    "event " + eventId + " was already processed with another payload");
            case EXACT_DUPLICATE -> decisions.decisionFor(eventId).ifPresentOrElse(original -> {
                decisions.rearm(original);
                log.info("{} {} for order {} is a duplicate, original decision {} kept for redelivery", eventType,
                        eventId, orderId, original);
            }, () -> log.info("{} {} for order {} is a duplicate without a reply", eventType, eventId, orderId));
            case UNPROVEN_DUPLICATE -> log.warn("{} {} for order {} was processed before decisions were recorded; "
                    + "no decision can be proven, nothing is sent", eventType, eventId, orderId);
            case FIRST_SEEN -> throw new IllegalStateException("not a duplicate");
        }
        return SagaOutcome.DUPLICATE;
    }

    private DispatchTimeoutStore.Intent requireScheduledIntent(MedicationOrderEntity order, UUID eventId,
                                                               Instant occurredAt) {
        Optional<DispatchTimeoutStore.Intent> intent = timeouts.intentOf(eventId)
                .filter(scheduled -> scheduled.orderId().equals(order.getId()));
        if (intent.isEmpty()) {
            if (order.getStatus() == OrderStatus.PLACED) {
                throw new SagaEventNotApplicableYetException(DISPATCH_TIMED_OUT, order.getId(), order.getStatus());
            }
            throw new SagaEventRejectedException(DISPATCH_TIMED_OUT, order.getId(),
                    "timeout " + eventId + " was not scheduled for this order");
        }
        if (!intent.get().deadline().equals(occurredAt)) {
            throw new SagaEventRejectedException(DISPATCH_TIMED_OUT, order.getId(), "timeout " + eventId + " at "
                    + occurredAt + " does not match its scheduled deadline " + intent.get().deadline());
        }
        return intent.get();
    }

    private DispatchAttempts attemptsOf(UUID orderId) {
        return new DispatchAttempts(timeouts.currentAttempt(orderId).orElse(0), races.findAll(orderId));
    }

    private void applyStockEffect(MedicationOrderEntity order, StockEffect effect) {
        if (effect == StockEffect.NONE) {
            return;
        }
        StockItemEntity stock = stockItems.findForUpdate(order.getDrugCode())
                .orElseThrow(() -> new IllegalStateException("No stock row for " + order.getDrugCode()));
        if (effect == StockEffect.CONSUME) {
            stockBO.consume(stock, order.getQty());
        } else {
            stockBO.release(stock, order.getQty());
        }
        log.info("Stock {} for order {}: {} x {}", effect, order.getId(), order.getQty(), order.getDrugCode());
    }

    private MedicationOrderEntity lock(UUID orderId) {
        return orders.findForUpdate(orderId).orElseThrow(() -> new NotFoundException("Order", orderId));
    }

    private byte[] fingerprintOf(SpecificRecord event) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(codec.encode(event));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is not available", missing);
        }
    }

    private byte[] semanticFingerprintOf(RobotAssigned event) {
        return fingerprintOf(RobotAssigned.newBuilder(event).setEventId(EVENT_ID_EXCLUDED_FROM_CONTENT).build());
    }

    private static String currentTraceId() {
        String traceId = MDC.get(TraceHeaders.MDC_TRACE_ID);
        return traceId == null || traceId.isBlank() ? UUID.randomUUID().toString() : traceId;
    }

    private record Candidate(String missionId, String robotId, byte[] fingerprint, byte[] semanticFingerprint) {
        static final Candidate NONE = new Candidate(null, null, null, null);
    }
}
