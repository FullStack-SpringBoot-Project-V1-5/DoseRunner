package tn.rnu.eniso.doserunner.order.bo;

import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.IllegalOrderTransitionException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Instant;
import java.util.Objects;

@Component
public class SagaBO {

    public static final String DISPATCH_TIMEOUT_REASON = "DISPATCH_TIMEOUT";
    public static final String MISSION_ABORTED_REASON_PREFIX = "MISSION_ABORTED_";

    private static final String ROBOT_ASSIGNED = "RobotAssigned";
    private static final String PICKUP_CONFIRMED = "PickupConfirmed";
    private static final String DELIVERY_CONFIRMED = "DeliveryConfirmed";
    private static final String MISSION_ABORTED = "MissionAborted";
    private static final String DISPATCH_TIMED_OUT = "DispatchTimedOut";

    public SagaStep assign(MedicationOrderEntity order, String robotId, String missionId, int etaSeconds,
                           Instant now) {
        requireText(ROBOT_ASSIGNED, order, robotId, "robotId");
        requireText(ROBOT_ASSIGNED, order, missionId, "missionId");
        if (etaSeconds < 0) {
            throw new SagaEventRejectedException(ROBOT_ASSIGNED, order.getId(), "negative etaSeconds " + etaSeconds);
        }
        return switch (order.getStatus()) {
            case VALIDATED -> {
                OrderTransitions.moveTo(order, OrderStatus.ASSIGNED, now);
                order.assignMission(robotId, missionId, etaSeconds);
                yield SagaStep.applied(StockEffect.NONE);
            }
            case ASSIGNED -> {
                if (!missionId.equals(order.getMissionId())) {
                    throw new SagaEventRejectedException(ROBOT_ASSIGNED, order.getId(),
                            "order is already on mission " + order.getMissionId());
                }
                yield SagaStep.ignored("mission " + missionId + " already recorded");
            }
            case PLACED -> throw new SagaEventNotApplicableYetException(ROBOT_ASSIGNED, order.getId(),
                    order.getStatus());
            case MANUAL_DELIVERY -> SagaStep.ignored("late assignment, the order is already in manual delivery");
            case PICKED_UP, DELIVERED, CANCELLED -> SagaStep.ignored("stale assignment for a "
                    + order.getStatus() + " order");
        };
    }

    public SagaStep pickUp(MedicationOrderEntity order, String robotId, Instant now) {
        requireText(PICKUP_CONFIRMED, order, robotId, "robotId");
        return switch (order.getStatus()) {
            case ASSIGNED -> handOverToRobot(order, robotId, now);
            case PLACED, VALIDATED -> throw new SagaEventNotApplicableYetException(PICKUP_CONFIRMED, order.getId(),
                    order.getStatus());
            case PICKED_UP, DELIVERED, MANUAL_DELIVERY -> SagaStep.ignored("pickup already settled, order is "
                    + order.getStatus());
            case CANCELLED -> throw new SagaEventRejectedException(PICKUP_CONFIRMED, order.getId(),
                    "a cancelled order is never picked up");
        };
    }

    public SagaStep deliver(MedicationOrderEntity order, String robotId, String nurseId, Instant now) {
        requireText(DELIVERY_CONFIRMED, order, robotId, "robotId");
        requireText(DELIVERY_CONFIRMED, order, nurseId, "nurseId");
        return switch (order.getStatus()) {
            case PICKED_UP -> handOverToNurse(order, robotId, nurseId, now);
            case PLACED, VALIDATED, ASSIGNED -> throw new SagaEventNotApplicableYetException(DELIVERY_CONFIRMED,
                    order.getId(), order.getStatus());
            case DELIVERED, MANUAL_DELIVERY -> SagaStep.ignored("delivery already settled, order is "
                    + order.getStatus());
            case CANCELLED -> throw new SagaEventRejectedException(DELIVERY_CONFIRMED, order.getId(),
                    "a cancelled order is never delivered");
        };
    }

    public SagaStep confirmPickup(MedicationOrderEntity order, String robotId, Instant now) {
        requireText(PICKUP_CONFIRMED, order, robotId, "robotId");
        requireStatus(order, OrderStatus.ASSIGNED, OrderStatus.PICKED_UP);
        return handOverToRobot(order, robotId, now);
    }

    public SagaStep confirmDelivery(MedicationOrderEntity order, String robotId, String nurseId, Instant now) {
        requireText(DELIVERY_CONFIRMED, order, robotId, "robotId");
        requireText(DELIVERY_CONFIRMED, order, nurseId, "nurseId");
        requireStatus(order, OrderStatus.PICKED_UP, OrderStatus.DELIVERED);
        return handOverToNurse(order, robotId, nurseId, now);
    }

    public SagaStep abortMission(MedicationOrderEntity order, String missionId, String reason,
                                 boolean dispatchDeadlinePassed, Instant now) {
        requireText(MISSION_ABORTED, order, missionId, "missionId");
        String manualReason = MISSION_ABORTED_REASON_PREFIX + Objects.requireNonNull(reason, "reason");
        return switch (order.getStatus()) {
            case ASSIGNED -> {
                if (!missionId.equals(order.getMissionId())) {
                    yield SagaStep.ignored("abort of mission " + missionId + ", the order is on "
                            + order.getMissionId());
                }
                order.clearMission();
                if (dispatchDeadlinePassed) {
                    toManualDelivery(order, manualReason, now);
                    yield SagaStep.applied(StockEffect.RELEASE);
                }
                OrderTransitions.moveTo(order, OrderStatus.VALIDATED, now);
                yield SagaStep.applied(StockEffect.NONE);
            }
            case PICKED_UP -> {
                if (!missionId.equals(order.getMissionId())) {
                    throw new SagaEventRejectedException(MISSION_ABORTED, order.getId(),
                            "the medication is on mission " + order.getMissionId());
                }
                toManualDelivery(order, manualReason, now);
                yield SagaStep.applied(StockEffect.NONE);
            }
            case PLACED, VALIDATED -> throw new SagaEventNotApplicableYetException(MISSION_ABORTED, order.getId(),
                    order.getStatus());
            case DELIVERED, MANUAL_DELIVERY, CANCELLED -> SagaStep.ignored("abort after the order was settled as "
                    + order.getStatus());
        };
    }

    public SagaStep timeOut(MedicationOrderEntity order, Instant now) {
        return switch (order.getStatus()) {
            case VALIDATED -> {
                toManualDelivery(order, DISPATCH_TIMEOUT_REASON, now);
                yield SagaStep.applied(StockEffect.RELEASE);
            }
            case PLACED -> throw new SagaEventNotApplicableYetException(DISPATCH_TIMED_OUT, order.getId(),
                    order.getStatus());
            case ASSIGNED, PICKED_UP, DELIVERED, MANUAL_DELIVERY, CANCELLED -> SagaStep.ignored(
                    "timeout after the order moved on to " + order.getStatus());
        };
    }

    private static SagaStep handOverToRobot(MedicationOrderEntity order, String robotId, Instant now) {
        requireAssignedRobot(PICKUP_CONFIRMED, order, robotId);
        OrderTransitions.moveTo(order, OrderStatus.PICKED_UP, now);
        return SagaStep.applied(StockEffect.CONSUME);
    }

    private static SagaStep handOverToNurse(MedicationOrderEntity order, String robotId, String nurseId,
                                            Instant now) {
        requireAssignedRobot(DELIVERY_CONFIRMED, order, robotId);
        OrderTransitions.moveTo(order, OrderStatus.DELIVERED, now);
        order.setDeliveredTo(nurseId);
        return SagaStep.applied(StockEffect.NONE);
    }

    private static void requireStatus(MedicationOrderEntity order, OrderStatus expected, OrderStatus next) {
        if (order.getStatus() != expected) {
            throw new IllegalOrderTransitionException(order.getId(), order.getStatus(), next);
        }
    }

    private static void toManualDelivery(MedicationOrderEntity order, String reason, Instant now) {
        OrderTransitions.moveTo(order, OrderStatus.MANUAL_DELIVERY, now);
        order.setManualDeliveryReason(reason);
    }

    private static void requireAssignedRobot(String eventType, MedicationOrderEntity order, String robotId) {
        if (!robotId.equals(order.getRobotId())) {
            throw new SagaEventRejectedException(eventType, order.getId(),
                    "robot " + robotId + " is not the assigned robot " + order.getRobotId());
        }
    }

    private static void requireText(String eventType, MedicationOrderEntity order, String value, String field) {
        if (value == null || value.isBlank()) {
            throw new SagaEventRejectedException(eventType, order.getId(), field + " is required");
        }
    }
}
