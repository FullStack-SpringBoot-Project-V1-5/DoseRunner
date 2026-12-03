package tn.rnu.eniso.doserunner.order.bo;

import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.order.dao.DispatchRace;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DispatchArbitrationBOTest {

    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");

    private final DispatchArbitrationBO arbitration = new DispatchArbitrationBO(new SagaBO());

    @Test
    void theFirstCandidateForAValidatedOrderIsAcceptedAndWinsTheRace() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, Optional.empty(), "R-01", "M-1", 30, NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.ACCEPTED);
        assertThat(verdict.winner()).isEqualTo(DispatchRace.Winner.ACCEPTED);
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.NONE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.getMissionId()).isEqualTo("M-1");
    }

    @Test
    void aCandidateForAnOrderNotYetValidatedIsRetriedLater() {
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.PLACED), Optional.empty(),
                "R-01", "M-1", 30, NOW)).isInstanceOf(SagaEventNotApplicableYetException.class);
    }

    @Test
    void everyCandidateAfterATimeoutIsRejectedAndChangesNothing() {
        MedicationOrderEntity order = orderIn(OrderStatus.MANUAL_DELIVERY);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, Optional.of(timedOutRace(order)), "R-01",
                "M-1", 30, NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.REJECTED);
        assertThat(verdict.rejectionReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(verdict.decidesTheRace()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(order.getRobotId()).isNull();
    }

    @Test
    void theAcceptedCandidateReusesItsAcceptanceAndAnyOtherCandidateIsRejected() {
        MedicationOrderEntity order = orderIn(OrderStatus.PICKED_UP);
        Optional<DispatchRace> race = Optional.of(acceptedRace(order, "M-1", "R-01"));

        assertThat(arbitration.arbitrateAssignment(order, race, "R-01", "M-1", 30, NOW).reply())
                .isEqualTo(DispatchVerdict.Reply.REUSE_ACCEPTANCE);
        DispatchVerdict other = arbitration.arbitrateAssignment(order, race, "R-02", "M-1", 30, NOW);
        assertThat(other.reply()).isEqualTo(DispatchVerdict.Reply.REJECTED);
        assertThat(other.rejectionReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PICKED_UP);
    }

    @Test
    void ordersWithoutAProvableDecisionAreNotDispatchable() {
        MedicationOrderEntity legacyTimeout = orderIn(OrderStatus.MANUAL_DELIVERY);
        legacyTimeout.setManualDeliveryReason(SagaBO.DISPATCH_TIMEOUT_REASON);

        assertThat(arbitration.arbitrateAssignment(legacyTimeout, Optional.empty(), "R-01", "M-1", 30, NOW)
                .rejectionReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(arbitration.arbitrateAssignment(orderIn(OrderStatus.CANCELLED), Optional.empty(), "R-01", "M-1",
                30, NOW).rejectionReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
        assertThat(arbitration.arbitrateAssignment(orderIn(OrderStatus.ASSIGNED), Optional.empty(), "R-01", "M-1",
                30, NOW).rejectionReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
    }

    @Test
    void aCandidateWithoutRobotOrMissionIsRefused() {
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.VALIDATED), Optional.empty(),
                " ", "M-1", 30, NOW)).isInstanceOf(SagaEventRejectedException.class);
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.VALIDATED), Optional.empty(),
                "R-01", null, 30, NOW)).isInstanceOf(SagaEventRejectedException.class);
    }

    @Test
    void aTimeoutBeforeAnyAcceptanceWinsReleasesTheStockAndRepliesTimedOut() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order, Optional.empty(), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.TIMED_OUT);
        assertThat(verdict.winner()).isEqualTo(DispatchRace.Winner.TIMED_OUT);
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.RELEASE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    @Test
    void aTimeoutAfterTheAcceptanceIsANoOpForDispatch() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order, Optional.of(acceptedRace(order, "M-1", "R-01")),
                NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.NONE);
        assertThat(verdict.step().applied()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
    }

    @Test
    void aTimeoutAfterAnAbortedAcceptedMissionFallsBackToManualDeliveryWithoutReply() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order, Optional.of(acceptedRace(order, "M-1", "R-01")),
                NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.NONE);
        assertThat(verdict.decidesTheRace()).isFalse();
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.RELEASE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    @Test
    void aTimeoutForAnOrderNotYetValidatedIsRetriedLater() {
        assertThatThrownBy(() -> arbitration.arbitrateTimeout(orderIn(OrderStatus.PLACED), Optional.empty(), NOW))
                .isInstanceOf(SagaEventNotApplicableYetException.class);
    }

    private static DispatchRace acceptedRace(MedicationOrderEntity order, String missionId, String robotId) {
        return new DispatchRace(order.getId(), DispatchRace.Winner.ACCEPTED, UUID.randomUUID(), missionId, robotId,
                new byte[32], UUID.randomUUID(), NOW);
    }

    private static DispatchRace timedOutRace(MedicationOrderEntity order) {
        return new DispatchRace(order.getId(), DispatchRace.Winner.TIMED_OUT, UUID.randomUUID(), null, null, null,
                UUID.randomUUID(), NOW);
    }

    private static MedicationOrderEntity orderIn(OrderStatus status) {
        MedicationOrderEntity order = new MedicationOrderEntity(UUID.randomUUID(), "P-1", "MORPH-10", 2, true,
                "CARDIO-2", "214", "u-nurse", NOW.minusSeconds(60));
        order.setStatus(status);
        return order;
    }
}
