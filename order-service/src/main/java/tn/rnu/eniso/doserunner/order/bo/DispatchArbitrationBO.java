package tn.rnu.eniso.doserunner.order.bo;

import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.order.dao.DispatchRace;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

@Component
public class DispatchArbitrationBO {

    public static final String DISPATCH_TIMEOUT = SagaBO.DISPATCH_TIMEOUT_REASON;
    public static final String OTHER_ASSIGNMENT_ACCEPTED = "OTHER_ASSIGNMENT_ACCEPTED";
    public static final String ORDER_NOT_DISPATCHABLE = "ORDER_NOT_DISPATCHABLE";
    public static final String REPLACEMENT_LIMIT_REACHED = "REPLACEMENT_LIMIT_REACHED";
    public static final Set<String> REPLACEABLE_ABORT_REASONS = Set.of("ROBOT_FAULT", "LOW_BATTERY", "PATH_BLOCKED");

    private static final String ROBOT_ASSIGNED = "RobotAssigned";
    private static final String DISPATCH_TIMED_OUT = "DispatchTimedOut";
    private static final String MISSION_ABORTED = "MissionAborted";

    private final SagaBO saga;

    public DispatchArbitrationBO(SagaBO saga) {
        this.saga = saga;
    }

    public DispatchVerdict arbitrateAssignment(MedicationOrderEntity order, DispatchAttempts attempts,
                                               AssignmentCandidate candidate, Instant now) {
        requireText(ROBOT_ASSIGNED, order, candidate.robotId(), "robotId");
        requireText(ROBOT_ASSIGNED, order, candidate.missionId(), "missionId");
        Optional<DispatchRace> earlier = attempts.acceptanceOf(candidate.missionId());
        if (earlier.isPresent() && earlier.get().aborted()) {
            throw new SagaEventRejectedException(ROBOT_ASSIGNED, order.getId(), "mission " + candidate.missionId()
                    + " was accepted in attempt " + earlier.get().attempt() + " and aborted, it cannot be accepted again");
        }
        Optional<DispatchRace> race = attempts.currentRace();
        if (race.isPresent()) {
            return afterTheRace(order, attempts, race.get(), candidate);
        }
        return switch (order.getStatus()) {
            case VALIDATED -> DispatchVerdict.accepted(saga.assign(order, candidate.robotId(), candidate.missionId(),
                    candidate.etaSeconds(), now));
            case PLACED -> throw new SagaEventNotApplicableYetException(ROBOT_ASSIGNED, order.getId(),
                    order.getStatus());
            case MANUAL_DELIVERY -> DispatchVerdict.rejected(
                    DISPATCH_TIMEOUT.equals(order.getManualDeliveryReason()) ? DISPATCH_TIMEOUT : ORDER_NOT_DISPATCHABLE,
                    "the order went to manual delivery before an acceptance of attempt " + attempts.current());
            case ASSIGNED, PICKED_UP, DELIVERED, CANCELLED -> DispatchVerdict.rejected(ORDER_NOT_DISPATCHABLE,
                    "no provable initial decision for a " + order.getStatus() + " order");
        };
    }

    public DispatchVerdict arbitrateTimeout(MedicationOrderEntity order, DispatchAttempts attempts, int timeoutAttempt,
                                            Instant now) {
        if (timeoutAttempt < attempts.current()) {
            return DispatchVerdict.withoutReply(SagaStep.ignored("timeout of attempt " + timeoutAttempt
                    + " was superseded by attempt " + attempts.current()));
        }
        Optional<DispatchRace> race = attempts.race(timeoutAttempt);
        if (race.isPresent()) {
            return timeoutAfterTheRace(order, race.get(), now);
        }
        return switch (order.getStatus()) {
            case VALIDATED -> DispatchVerdict.timedOut(saga.timeOut(order, now));
            case PLACED -> throw new SagaEventNotApplicableYetException(DISPATCH_TIMED_OUT, order.getId(),
                    order.getStatus());
            case ASSIGNED, PICKED_UP, DELIVERED, MANUAL_DELIVERY, CANCELLED -> DispatchVerdict.withoutReply(
                    SagaStep.ignored("timeout of a " + order.getStatus() + " order without an initial decision"));
        };
    }

    public AbortVerdict arbitrateAbort(MedicationOrderEntity order, DispatchAttempts attempts, String missionId,
                                       String robotId, String reason, Instant now) {
        requireText(MISSION_ABORTED, order, missionId, "missionId");
        requireText(MISSION_ABORTED, order, robotId, "robotId");
        requireText(MISSION_ABORTED, order, reason, "reason");
        Optional<DispatchRace> acceptance = attempts.acceptanceOf(missionId);
        if (acceptance.isPresent() && acceptance.get().aborted()) {
            return AbortVerdict.ignored(SagaStep.ignored("mission " + missionId + " of attempt "
                    + acceptance.get().attempt() + " was already aborted"));
        }
        boolean currentMission = missionId.equals(order.getMissionId());
        if (currentMission && !robotId.equals(order.getRobotId())) {
            throw new SagaEventRejectedException(MISSION_ABORTED, order.getId(), "mission " + missionId
                    + " runs on robot " + order.getRobotId() + ", not " + robotId);
        }
        Optional<DispatchRace> abortedRace = acceptance.filter(race -> currentMission
                && race.attempt() == attempts.current() && race.winner() == DispatchRace.Winner.ACCEPTED);
        boolean replace = order.getStatus() == OrderStatus.ASSIGNED && abortedRace.isPresent()
                && attempts.replacementsLeft() && REPLACEABLE_ABORT_REASONS.contains(reason);
        SagaStep step = saga.abortMission(order, missionId, reason, !replace, now);
        if (!step.applied()) {
            return AbortVerdict.ignored(step);
        }
        return new AbortVerdict(step,
                abortedRace.map(race -> OptionalInt.of(race.attempt())).orElse(OptionalInt.empty()),
                replace ? OptionalInt.of(attempts.current() + 1) : OptionalInt.empty());
    }

    private static DispatchVerdict afterTheRace(MedicationOrderEntity order, DispatchAttempts attempts,
                                                DispatchRace race, AssignmentCandidate candidate) {
        if (race.aborted()) {
            return attempts.exhausted()
                    ? DispatchVerdict.rejected(REPLACEMENT_LIMIT_REACHED, "the initial assignment and "
                            + DispatchAttempts.LAST_ATTEMPT + " replacements were aborted")
                    : DispatchVerdict.rejected(ORDER_NOT_DISPATCHABLE, "the mission of attempt " + race.attempt()
                            + " was aborted without a replacement");
        }
        if (race.winner() == DispatchRace.Winner.TIMED_OUT) {
            return DispatchVerdict.rejected(DISPATCH_TIMEOUT, "the dispatch timeout already won");
        }
        if (!race.missionId().equals(candidate.missionId())) {
            return DispatchVerdict.rejected(OTHER_ASSIGNMENT_ACCEPTED,
                    "mission " + race.missionId() + " on robot " + race.robotId() + " was already accepted");
        }
        if (race.assignmentSemanticFingerprint() == null) {
            throw new SagaEventRejectedException(ROBOT_ASSIGNED, order.getId(), "mission " + candidate.missionId()
                    + " was accepted without a recorded assignment content, a replay cannot be proven equivalent");
        }
        if (!Arrays.equals(race.assignmentSemanticFingerprint(), candidate.semanticFingerprint())) {
            throw new SagaEventRejectedException(ROBOT_ASSIGNED, order.getId(), "replay of accepted mission "
                    + candidate.missionId() + " carries different assignment content");
        }
        return DispatchVerdict.reuseAcceptance();
    }

    private DispatchVerdict timeoutAfterTheRace(MedicationOrderEntity order, DispatchRace race, Instant now) {
        if (race.winner() == DispatchRace.Winner.ACCEPTED && order.getStatus() == OrderStatus.VALIDATED) {
            return DispatchVerdict.withoutReply(saga.timeOut(order, now));
        }
        return DispatchVerdict.withoutReply(SagaStep.ignored(race.winner() + " already won attempt " + race.attempt()));
    }

    private static void requireText(String eventType, MedicationOrderEntity order, String value, String field) {
        if (value == null || value.isBlank()) {
            throw new SagaEventRejectedException(eventType, order.getId(), field + " is required");
        }
    }
}
