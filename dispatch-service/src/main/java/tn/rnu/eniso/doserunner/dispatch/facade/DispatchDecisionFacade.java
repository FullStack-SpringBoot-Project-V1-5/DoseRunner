package tn.rnu.eniso.doserunner.dispatch.facade;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.dispatch.dao.DispatchMessageStore;

@Service
public class DispatchDecisionFacade {
    private final DispatchMessageStore store;
    private final DispatchFacade dispatch;
    private final AvroMessageCodec codec;

    public DispatchDecisionFacade(DispatchMessageStore store, DispatchFacade dispatch, AvroMessageCodec codec) {
        this.store = store;
        this.dispatch = dispatch;
        this.codec = codec;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void process(DispatchDecision event) {
        UUID eventId = OrderValidatedFacade.uuid(event.getEventId());
        UUID orderId = OrderValidatedFacade.uuid(event.getOrderId());
        UUID causeId = OrderValidatedFacade.uuid(event.getCausationEventId());
        if (event.getOccurredAt() == null || event.getOutcome() == null || event.getOutcome() == DispatchDecisionOutcome.UNKNOWN)
            throw new IllegalArgumentException("Missing or unknown dispatch decision");
        boolean timeout = event.getOutcome() == DispatchDecisionOutcome.TIMED_OUT;
        boolean accepted = event.getOutcome() == DispatchDecisionOutcome.ACCEPTED;
        UUID missionId = event.getMissionId() == null ? null : OrderValidatedFacade.uuid(event.getMissionId());
        if (timeout ? missionId != null || event.getRobotId() != null : missionId == null
                || event.getRobotId() == null || event.getRobotId().isBlank())
            throw new IllegalArgumentException("Invalid decision mission binding");
        if (accepted ? event.getReason() != null : timeout ? !"DISPATCH_TIMEOUT".equals(event.getReason())
                : !java.util.Set.of("DISPATCH_TIMEOUT", "OTHER_ASSIGNMENT_ACCEPTED", "ORDER_NOT_DISPATCHABLE")
                    .contains(Objects.requireNonNullElse(event.getReason(), "")))
            throw new IllegalArgumentException("Invalid dispatch decision reason");
        String hash;
        try { hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(codec.encode(event))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        store.lock();
        var hashes = store.eventHashes(eventId);
        if (!hashes.isEmpty()) {
            if (!hashes.getFirst().equals(hash)) throw new IllegalArgumentException("Conflicting eventId reuse");
            return;
        }
        var candidate = store.candidate(orderId);
        if (candidate.isPresent() && candidate.get().state().equals("LEGACY_RECONCILE"))
            throw new IllegalStateException("Legacy mission requires operator reconciliation");
        if (!timeout) {
            var bound = candidate.orElseThrow(() -> new IllegalArgumentException("Unknown assignment decision"));
            if (!bound.missionId().equals(missionId) || !bound.robotId().equals(event.getRobotId())
                    || !bound.assignmentEventId().equals(causeId))
                throw new IllegalArgumentException("Conflicting assignment decision binding");
        }
        var previous = store.outcome(orderId);
        if (previous.isPresent()) {
            var old = previous.get();
            boolean same = old.outcome().equals(event.getOutcome().name()) && old.causeId().equals(causeId)
                && Objects.equals(old.missionId(), missionId) && Objects.equals(old.robotId(), event.getRobotId())
                && Objects.equals(old.reason(), event.getReason());
            boolean timeoutRejection = "DISPATCH_TIMEOUT".equals(old.reason()) && "DISPATCH_TIMEOUT".equals(event.getReason())
                && !old.outcome().equals("ACCEPTED") && !accepted
                && (old.outcome().equals("TIMED_OUT") != timeout);
            if (!same && !timeoutRejection) throw new IllegalArgumentException("Conflicting authoritative dispatch outcomes");
        } else {
            store.recordOutcome(orderId, new DispatchMessageStore.Outcome(event.getOutcome().name(), eventId, causeId,
                missionId, event.getRobotId(), event.getReason()));
            if (accepted) {
                store.accept(orderId, eventId);
            } else {
                store.suppress(orderId);
                dispatch.releaseUnaccepted(orderId, candidate.map(DispatchMessageStore.Candidate::missionId).orElse(null));
            }
        }
        store.recordEvent(eventId, orderId, hash);
    }
}
