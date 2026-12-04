package tn.rnu.eniso.doserunner.order.bo;

import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.order.dao.DispatchRace;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DispatchArbitrationBOTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final String MISSION = "6f1c2a52-6c5e-4b1e-9a33-0d8f4c1b2a01";
    private static final String OTHER_MISSION = "6f1c2a52-6c5e-4b1e-9a33-0d8f4c1b2a02";

    private final DispatchArbitrationBO arbitration = new DispatchArbitrationBO(new SagaBO());

    @Test
    void theFirstCandidateForAValidatedOrderIsAcceptedAndWinsTheRace() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, Optional.empty(), candidate("R-01", MISSION, 1),
                NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.ACCEPTED);
        assertThat(verdict.winner()).isEqualTo(DispatchRace.Winner.ACCEPTED);
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.NONE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.getMissionId()).isEqualTo(MISSION);
    }

    @Test
    void aCandidateForAnOrderNotYetValidatedIsRetriedLater() {
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.PLACED), Optional.empty(),
                candidate("R-01", MISSION, 1), NOW)).isInstanceOf(SagaEventNotApplicableYetException.class);
    }

    @Test
    void everyCandidateAfterATimeoutIsRejectedAndChangesNothing() {
        MedicationOrderEntity order = orderIn(OrderStatus.MANUAL_DELIVERY);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, Optional.of(timedOutRace(order)),
                candidate("R-01", MISSION, 1), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.REJECTED);
        assertThat(verdict.rejectionReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(verdict.decidesTheRace()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(order.getRobotId()).isNull();
    }

    @Test
    void anEquivalentReplayOfTheAcceptedMissionReusesItsAcceptanceEvenAfterPickup() {
        MedicationOrderEntity order = orderIn(OrderStatus.PICKED_UP);
        Optional<DispatchRace> race = Optional.of(acceptedRace(order, MISSION, "R-01", content(1)));

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, race, candidate("R-01", MISSION, 1), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.REUSE_ACCEPTANCE);
        assertThat(verdict.decidesTheRace()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PICKED_UP);
    }

    @Test
    void aReplayOfTheAcceptedMissionWithOtherContentFailsClosed() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);
        order.assignMission("R-01", MISSION, 30);
        Optional<DispatchRace> race = Optional.of(acceptedRace(order, MISSION, "R-01", content(1)));

        assertThatThrownBy(() -> arbitration.arbitrateAssignment(order, race, candidate("R-01", MISSION, 2), NOW))
                .isInstanceOf(SagaEventRejectedException.class)
                .hasMessageContaining("different assignment content");
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(order, race, candidate("R-09", MISSION, 1), NOW))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.getRobotId()).isEqualTo("R-01");
        assertThat(order.getEtaSeconds()).isEqualTo(30);
    }

    @Test
    void anAcceptanceWithoutRecordedContentCannotBeReusedByAFreshReplay() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);
        Optional<DispatchRace> race = Optional.of(acceptedRace(order, MISSION, "R-01", null));

        assertThatThrownBy(() -> arbitration.arbitrateAssignment(order, race, candidate("R-01", MISSION, 1), NOW))
                .isInstanceOf(SagaEventRejectedException.class)
                .hasMessageContaining("cannot be proven equivalent");
    }

    @Test
    void anotherMissionAfterTheAcceptanceGetsATargetedRejection() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);
        Optional<DispatchRace> race = Optional.of(acceptedRace(order, MISSION, "R-01", content(1)));

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, race, candidate("R-01", OTHER_MISSION, 1),
                NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.REJECTED);
        assertThat(verdict.rejectionReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");
    }

    @Test
    void ordersWithoutAProvableDecisionAreNotDispatchable() {
        MedicationOrderEntity legacyTimeout = orderIn(OrderStatus.MANUAL_DELIVERY);
        legacyTimeout.setManualDeliveryReason(SagaBO.DISPATCH_TIMEOUT_REASON);

        assertThat(arbitration.arbitrateAssignment(legacyTimeout, Optional.empty(), candidate("R-01", MISSION, 1), NOW)
                .rejectionReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(arbitration.arbitrateAssignment(orderIn(OrderStatus.CANCELLED), Optional.empty(),
                candidate("R-01", MISSION, 1), NOW).rejectionReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
        assertThat(arbitration.arbitrateAssignment(orderIn(OrderStatus.ASSIGNED), Optional.empty(),
                candidate("R-01", MISSION, 1), NOW).rejectionReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
    }

    @Test
    void aCandidateWithoutRobotOrMissionIsRefused() {
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.VALIDATED), Optional.empty(),
                candidate(" ", MISSION, 1), NOW)).isInstanceOf(SagaEventRejectedException.class);
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.VALIDATED), Optional.empty(),
                candidate("R-01", null, 1), NOW)).isInstanceOf(SagaEventRejectedException.class);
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

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order,
                Optional.of(acceptedRace(order, MISSION, "R-01", content(1))), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.NONE);
        assertThat(verdict.step().applied()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
    }

    @Test
    void aTimeoutAfterAnAbortedAcceptedMissionFallsBackToManualDeliveryWithoutReply() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order,
                Optional.of(acceptedRace(order, MISSION, "R-01", content(1))), NOW);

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

    private static AssignmentCandidate candidate(String robotId, String missionId, int contentVersion) {
        byte[] semantic = content(contentVersion);
        semantic[1] = (byte) robotId.hashCode();
        return new AssignmentCandidate(robotId, missionId, 30, semantic);
    }

    private static byte[] content(int version) {
        byte[] fingerprint = new byte[32];
        Arrays.fill(fingerprint, (byte) version);
        fingerprint[1] = (byte) "R-01".hashCode();
        return fingerprint;
    }

    private static DispatchRace acceptedRace(MedicationOrderEntity order, String missionId, String robotId,
                                             byte[] semanticFingerprint) {
        return new DispatchRace(order.getId(), DispatchRace.Winner.ACCEPTED, UUID.randomUUID(), missionId, robotId,
                new byte[32], semanticFingerprint, UUID.randomUUID(), NOW);
    }

    private static DispatchRace timedOutRace(MedicationOrderEntity order) {
        return new DispatchRace(order.getId(), DispatchRace.Winner.TIMED_OUT, UUID.randomUUID(), null, null, null, null,
                UUID.randomUUID(), NOW);
    }

    private static MedicationOrderEntity orderIn(OrderStatus status) {
        MedicationOrderEntity order = new MedicationOrderEntity(UUID.randomUUID(), "P-1", "MORPH-10", 2, true,
                "CARDIO-2", "214", "u-nurse", NOW.minusSeconds(60));
        order.setStatus(status);
        return order;
    }
}
