package tn.rnu.eniso.doserunner.order.bo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.IllegalOrderTransitionException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SagaBOTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    private final SagaBO saga = new SagaBO();

    @Test
    void assignmentMovesAValidatedOrderToAssignedAndRecordsTheMission() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        SagaStep step = saga.assign(order, "R-01", "M-1", 42, NOW);

        assertThat(step).isEqualTo(SagaStep.applied(StockEffect.NONE));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.getRobotId()).isEqualTo("R-01");
        assertThat(order.getMissionId()).isEqualTo("M-1");
        assertThat(order.getEtaSeconds()).isEqualTo(42);
        assertThat(order.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void theSameAssignmentTwiceIsIgnoredButAnotherMissionIsRejected() {
        MedicationOrderEntity order = assigned("R-01", "M-1");

        assertThat(saga.assign(order, "R-01", "M-1", 42, NOW).applied()).isFalse();
        assertThatThrownBy(() -> saga.assign(order, "R-02", "M-2", 10, NOW))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThat(order.getMissionId()).isEqualTo("M-1");
    }

    @Test
    void anAssignmentBeforeValidationIsRetriedLater() {
        assertThatThrownBy(() -> saga.assign(orderIn(OrderStatus.PLACED), "R-01", "M-1", 42, NOW))
                .isInstanceOf(SagaEventNotApplicableYetException.class);
    }

    @Test
    void aLateAssignmentAfterTheDispatchTimeoutIsIgnored() {
        MedicationOrderEntity order = orderIn(OrderStatus.MANUAL_DELIVERY);

        assertThat(saga.assign(order, "R-01", "M-1", 42, NOW).applied()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(order.getRobotId()).isNull();
    }

    @Test
    void pickupByTheAssignedRobotConsumesTheReservedStock() {
        MedicationOrderEntity order = assigned("R-01", "M-1");

        assertThat(saga.pickUp(order, "R-01", NOW)).isEqualTo(SagaStep.applied(StockEffect.CONSUME));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PICKED_UP);
    }

    @Test
    void pickupByAnotherRobotIsRejected() {
        MedicationOrderEntity order = assigned("R-01", "M-1");

        assertThatThrownBy(() -> saga.pickUp(order, "R-09", NOW)).isInstanceOf(SagaEventRejectedException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
    }

    @Test
    void pickupBeforeAssignmentIsRetriedLater() {
        assertThatThrownBy(() -> saga.pickUp(orderIn(OrderStatus.VALIDATED), "R-01", NOW))
                .isInstanceOf(SagaEventNotApplicableYetException.class);
    }

    @Test
    void deliveryAfterPickupCompletesTheOrderForTheNurse() {
        MedicationOrderEntity order = assigned("R-01", "M-1");
        saga.pickUp(order, "R-01", NOW);

        assertThat(saga.deliver(order, "R-01", "u-nurse-7", NOW)).isEqualTo(SagaStep.applied(StockEffect.NONE));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getDeliveredTo()).isEqualTo("u-nurse-7");
        assertThat(saga.deliver(order, "R-01", "u-nurse-7", NOW).applied()).isFalse();
    }

    @Test
    void timeoutOfAnUnassignedOrderSendsItToManualDeliveryAndReleasesTheStock() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        assertThat(saga.timeOut(order, NOW)).isEqualTo(SagaStep.applied(StockEffect.RELEASE));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(order.getManualDeliveryReason()).isEqualTo(SagaBO.DISPATCH_TIMEOUT_REASON);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"ASSIGNED", "PICKED_UP", "DELIVERED", "MANUAL_DELIVERY",
            "CANCELLED"})
    void timeoutIsIgnoredOnceTheOrderMovedOn(OrderStatus status) {
        MedicationOrderEntity order = orderIn(status);

        assertThat(saga.timeOut(order, NOW).applied()).isFalse();
        assertThat(order.getStatus()).isEqualTo(status);
    }

    @Test
    void abortBeforePickupPutsTheOrderBackInTheDispatchQueue() {
        MedicationOrderEntity order = assigned("R-01", "M-1");

        assertThat(saga.abortMission(order, "M-1", "ROBOT_FAULT", false, NOW))
                .isEqualTo(SagaStep.applied(StockEffect.NONE));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.VALIDATED);
        assertThat(order.getRobotId()).isNull();
        assertThat(order.getMissionId()).isNull();
        assertThat(saga.assign(order, "R-02", "M-2", 30, NOW).applied()).isTrue();
    }

    @Test
    void abortBeforePickupAfterTheDispatchDeadlineFallsBackToManualDelivery() {
        MedicationOrderEntity order = assigned("R-01", "M-1");

        assertThat(saga.abortMission(order, "M-1", "LOW_BATTERY", true, NOW))
                .isEqualTo(SagaStep.applied(StockEffect.RELEASE));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(order.getManualDeliveryReason()).isEqualTo("MISSION_ABORTED_LOW_BATTERY");
    }

    @Test
    void abortAfterPickupNeedsAManualDeliveryAndKeepsTheStockConsumed() {
        MedicationOrderEntity order = assigned("R-01", "M-1");
        saga.pickUp(order, "R-01", NOW);

        assertThat(saga.abortMission(order, "M-1", "PATH_BLOCKED", false, NOW))
                .isEqualTo(SagaStep.applied(StockEffect.NONE));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(order.getManualDeliveryReason()).isEqualTo("MISSION_ABORTED_PATH_BLOCKED");
    }

    @Test
    void anAbortOfAnOlderMissionIsIgnored() {
        MedicationOrderEntity order = assigned("R-02", "M-2");

        assertThat(saga.abortMission(order, "M-1", "ROBOT_FAULT", false, NOW).applied()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
    }

    @Test
    void eventsWithMissingIdentifiersAreRejected() {
        assertThatThrownBy(() -> saga.assign(orderIn(OrderStatus.VALIDATED), " ", "M-1", 1, NOW))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThatThrownBy(() -> saga.assign(orderIn(OrderStatus.VALIDATED), "R-01", "M-1", -1, NOW))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThatThrownBy(() -> saga.deliver(orderIn(OrderStatus.PICKED_UP), "R-01", null, NOW))
                .isInstanceOf(SagaEventRejectedException.class);
    }

    @Test
    void aConfirmedPickupFromTheRestApiNeedsAnAssignedOrder() {
        MedicationOrderEntity order = assigned("R-01", "M-1");

        assertThat(saga.confirmPickup(order, "R-01", NOW)).isEqualTo(SagaStep.applied(StockEffect.CONSUME));
        assertThatThrownBy(() -> saga.confirmPickup(order, "R-01", NOW))
                .isInstanceOf(IllegalOrderTransitionException.class);
        assertThatThrownBy(() -> saga.confirmPickup(orderIn(OrderStatus.VALIDATED), "R-01", NOW))
                .isInstanceOf(IllegalOrderTransitionException.class);
    }

    @Test
    void aConfirmedDeliveryFromTheRestApiNeedsAPickedUpOrderAndTheRightRobot() {
        MedicationOrderEntity order = assigned("R-01", "M-1");
        assertThatThrownBy(() -> saga.confirmDelivery(order, "R-01", "u-nurse", NOW))
                .isInstanceOf(IllegalOrderTransitionException.class);
        saga.confirmPickup(order, "R-01", NOW);

        assertThatThrownBy(() -> saga.confirmDelivery(order, "R-02", "u-nurse", NOW))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThat(saga.confirmDelivery(order, "R-01", "u-nurse", NOW).applied()).isTrue();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
    }

    private static MedicationOrderEntity assigned(String robotId, String missionId) {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);
        order.assignMission(robotId, missionId, 60);
        return order;
    }

    private static MedicationOrderEntity orderIn(OrderStatus status) {
        MedicationOrderEntity order = new MedicationOrderEntity(UUID.randomUUID(), "P-1", "MORPH-10", 2, true,
                "CARDIO-2", "214", "u-nurse", NOW.minusSeconds(60));
        order.setStatus(status);
        return order;
    }
}
