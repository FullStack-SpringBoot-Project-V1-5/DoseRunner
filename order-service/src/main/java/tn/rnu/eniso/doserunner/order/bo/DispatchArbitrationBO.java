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

@Component
public class DispatchArbitrationBO {

    public static final String DISPATCH_TIMEOUT = SagaBO.DISPATCH_TIMEOUT_REASON;
    public static final String OTHER_ASSIGNMENT_ACCEPTED = "OTHER_ASSIGNMENT_ACCEPTED";
    public static final String ORDER_NOT_DISPATCHABLE = "ORDER_NOT_DISPATCHABLE";

    private static final String ROBOT_ASSIGNED = "RobotAssigned";
    private static final String DISPATCH_TIMED_OUT = "DispatchTimedOut";

    private final SagaBO saga;

    public DispatchArbitrationBO(SagaBO saga) {
        this.saga = saga;
    }

    public DispatchVerdict arbitrateAssignment(MedicationOrderEntity order, Optional<DispatchRace> race,
                                               AssignmentCandidate candidate, Instant now) {
        requireText(order, candidate.robotId(), "robotId");
        requireText(order, candidate.missionId(), "missionId");
        if (race.isPresent()) {
            return afterTheRace(order, race.get(), candidate);
        }
        return switch (order.getStatus()) {
            case VALIDATED -> DispatchVerdict.accepted(saga.assign(order, candidate.robotId(), candidate.missionId(),
                    candidate.etaSeconds(), now));
            case PLACED -> throw new SagaEventNotApplicableYetException(ROBOT_ASSIGNED, order.getId(),
                    order.getStatus());
            case MANUAL_DELIVERY -> DispatchVerdict.rejected(
                    DISPATCH_TIMEOUT.equals(order.getManualDeliveryReason()) ? DISPATCH_TIMEOUT : ORDER_NOT_DISPATCHABLE,
                    "the order went to manual delivery before any acceptance");
            case ASSIGNED, PICKED_UP, DELIVERED, CANCELLED -> DispatchVerdict.rejected(ORDER_NOT_DISPATCHABLE,
                    "no provable initial decision for a " + order.getStatus() + " order");
        };
    }

    public DispatchVerdict arbitrateTimeout(MedicationOrderEntity order, Optional<DispatchRace> race, Instant now) {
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

    private static DispatchVerdict afterTheRace(MedicationOrderEntity order, DispatchRace race,
                                                AssignmentCandidate candidate) {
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
        return DispatchVerdict.withoutReply(SagaStep.ignored(race.winner() + " already won the initial dispatch"));
    }

    private static void requireText(MedicationOrderEntity order, String value, String field) {
        if (value == null || value.isBlank()) {
            throw new SagaEventRejectedException(ROBOT_ASSIGNED, order.getId(), field + " is required");
        }
    }
}
