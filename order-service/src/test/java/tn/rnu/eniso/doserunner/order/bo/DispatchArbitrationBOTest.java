package tn.rnu.eniso.doserunner.order.bo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tn.rnu.eniso.doserunner.order.dao.DispatchRace;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DispatchArbitrationBOTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final String MISSION = "6f1c2a52-6c5e-4b1e-9a33-0d8f4c1b2a01";
    private static final String OTHER_MISSION = "6f1c2a52-6c5e-4b1e-9a33-0d8f4c1b2a02";
    private static final String THIRD_MISSION = "6f1c2a52-6c5e-4b1e-9a33-0d8f4c1b2a03";

    private final DispatchArbitrationBO arbitration = new DispatchArbitrationBO(new SagaBO());

    @Test
    void theFirstCandidateForAValidatedOrderIsAcceptedAndWinsTheRace() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, initial(), candidate("R-01", MISSION, 1), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.ACCEPTED);
        assertThat(verdict.winner()).isEqualTo(DispatchRace.Winner.ACCEPTED);
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.NONE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.getMissionId()).isEqualTo(MISSION);
    }

    @Test
    void aCandidateForAnOrderNotYetValidatedIsRetriedLater() {
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.PLACED), initial(),
                candidate("R-01", MISSION, 1), NOW)).isInstanceOf(SagaEventNotApplicableYetException.class);
    }

    @Test
    void everyCandidateAfterATimeoutIsRejectedAndChangesNothing() {
        MedicationOrderEntity order = orderIn(OrderStatus.MANUAL_DELIVERY);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, attempts(0, timedOutRace(order, 0)),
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

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))), candidate("R-01", MISSION, 1), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.REUSE_ACCEPTANCE);
        assertThat(verdict.decidesTheRace()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PICKED_UP);
    }

    @Test
    void aReplayOfTheAcceptedMissionWithOtherContentFailsClosed() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);
        order.assignMission("R-01", MISSION, 30);
        DispatchAttempts attempts = attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1)));

        assertThatThrownBy(() -> arbitration.arbitrateAssignment(order, attempts, candidate("R-01", MISSION, 2), NOW))
                .isInstanceOf(SagaEventRejectedException.class)
                .hasMessageContaining("different assignment content");
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(order, attempts, candidate("R-09", MISSION, 1), NOW))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.getRobotId()).isEqualTo("R-01");
        assertThat(order.getEtaSeconds()).isEqualTo(30);
    }

    @Test
    void anAcceptanceWithoutRecordedContentCannotBeReusedByAFreshReplay() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);

        assertThatThrownBy(() -> arbitration.arbitrateAssignment(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", null)), candidate("R-01", MISSION, 1), NOW))
                .isInstanceOf(SagaEventRejectedException.class)
                .hasMessageContaining("cannot be proven equivalent");
    }

    @Test
    void anotherMissionAfterTheAcceptanceGetsATargetedRejection() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))),
                candidate("R-01", OTHER_MISSION, 1), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.REJECTED);
        assertThat(verdict.rejectionReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");
    }

    @Test
    void ordersWithoutAProvableDecisionAreNotDispatchable() {
        MedicationOrderEntity legacyTimeout = orderIn(OrderStatus.MANUAL_DELIVERY);
        legacyTimeout.setManualDeliveryReason(SagaBO.DISPATCH_TIMEOUT_REASON);

        assertThat(arbitration.arbitrateAssignment(legacyTimeout, initial(), candidate("R-01", MISSION, 1), NOW)
                .rejectionReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(arbitration.arbitrateAssignment(orderIn(OrderStatus.CANCELLED), initial(),
                candidate("R-01", MISSION, 1), NOW).rejectionReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
        assertThat(arbitration.arbitrateAssignment(orderIn(OrderStatus.ASSIGNED), initial(),
                candidate("R-01", MISSION, 1), NOW).rejectionReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
    }

    @Test
    void aCandidateWithoutRobotOrMissionIsRefused() {
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.VALIDATED), initial(),
                candidate(" ", MISSION, 1), NOW)).isInstanceOf(SagaEventRejectedException.class);
        assertThatThrownBy(() -> arbitration.arbitrateAssignment(orderIn(OrderStatus.VALIDATED), initial(),
                new AssignmentCandidate("R-01", null, 30, content(1)), NOW))
                .isInstanceOf(SagaEventRejectedException.class);
    }

    @Test
    void aTimeoutBeforeAnyAcceptanceWinsReleasesTheStockAndRepliesTimedOut() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order, initial(), 0, NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.TIMED_OUT);
        assertThat(verdict.winner()).isEqualTo(DispatchRace.Winner.TIMED_OUT);
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.RELEASE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    @Test
    void aTimeoutAfterTheAcceptanceIsANoOpForDispatch() {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))), 0, NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.NONE);
        assertThat(verdict.step().applied()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
    }

    @Test
    void aTimeoutOfALegacyAbortedAcceptanceFallsBackToManualDeliveryWithoutReply() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        DispatchVerdict verdict = arbitration.arbitrateTimeout(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))), 0, NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.NONE);
        assertThat(verdict.decidesTheRace()).isFalse();
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.RELEASE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    @Test
    void aTimeoutForAnOrderNotYetValidatedIsRetriedLater() {
        assertThatThrownBy(() -> arbitration.arbitrateTimeout(orderIn(OrderStatus.PLACED), initial(), 0, NOW))
                .isInstanceOf(SagaEventNotApplicableYetException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROBOT_FAULT", "LOW_BATTERY", "PATH_BLOCKED"})
    void aRobotSideAbortBeforePickupOpensTheNextAttemptAndKeepsTheStock(String reason) {
        MedicationOrderEntity order = assignedOn(MISSION, "R-01");

        AbortVerdict verdict = arbitration.arbitrateAbort(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))), MISSION, "R-01", reason, NOW);

        assertThat(verdict.step().applied()).isTrue();
        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.NONE);
        assertThat(verdict.abortedAttempt()).isEqualTo(OptionalInt.of(0));
        assertThat(verdict.openedAttempt()).isEqualTo(OptionalInt.of(1));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.VALIDATED);
        assertThat(order.getMissionId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"OPERATOR_CANCEL", "UNKNOWN"})
    void anOperatorOrUnknownAbortGoesStraightToManualDeliveryAndReleasesTheStock(String reason) {
        MedicationOrderEntity order = assignedOn(MISSION, "R-01");

        AbortVerdict verdict = arbitration.arbitrateAbort(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))), MISSION, "R-01", reason, NOW);

        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.RELEASE);
        assertThat(verdict.abortedAttempt()).isEqualTo(OptionalInt.of(0));
        assertThat(verdict.openedAttempt()).isEmpty();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    @Test
    void theAbortOfTheSecondReplacementExhaustsTheAttemptsAndGoesToManualDelivery() {
        MedicationOrderEntity order = assignedOn(THIRD_MISSION, "R-03");
        DispatchAttempts attempts = attempts(2, abortedRace(order, 0, MISSION, "R-01"),
                abortedRace(order, 1, OTHER_MISSION, "R-02"), acceptedRace(order, 2, THIRD_MISSION, "R-03", content(3)));

        AbortVerdict verdict = arbitration.arbitrateAbort(order, attempts, THIRD_MISSION, "R-03", "LOW_BATTERY", NOW);

        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.RELEASE);
        assertThat(verdict.abortedAttempt()).isEqualTo(OptionalInt.of(2));
        assertThat(verdict.openedAttempt()).isEmpty();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    @Test
    void anAbortAfterPickupIsManualDeliveryWithoutReplacementAndWithoutGivingStockBack() {
        MedicationOrderEntity order = assignedOn(MISSION, "R-01");
        order.setStatus(OrderStatus.PICKED_UP);

        AbortVerdict verdict = arbitration.arbitrateAbort(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))), MISSION, "R-01", "LOW_BATTERY", NOW);

        assertThat(verdict.step().stockEffect()).isEqualTo(StockEffect.NONE);
        assertThat(verdict.openedAttempt()).isEmpty();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    @Test
    void anAbortOfAnAlreadyAbortedMissionIsStaleAndChangesNothing() {
        MedicationOrderEntity order = assignedOn(OTHER_MISSION, "R-02");

        AbortVerdict verdict = arbitration.arbitrateAbort(order, attempts(1, abortedRace(order, 0, MISSION, "R-01"),
                acceptedRace(order, 1, OTHER_MISSION, "R-02", content(2))), MISSION, "R-01", "ROBOT_FAULT", NOW);

        assertThat(verdict.step().applied()).isFalse();
        assertThat(verdict.openedAttempt()).isEmpty();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.getMissionId()).isEqualTo(OTHER_MISSION);
    }

    @Test
    void anAbortNamingAnotherRobotForTheCurrentMissionIsRefused() {
        MedicationOrderEntity order = assignedOn(MISSION, "R-01");

        assertThatThrownBy(() -> arbitration.arbitrateAbort(order,
                attempts(0, acceptedRace(order, 0, MISSION, "R-01", content(1))), MISSION, "R-09", "LOW_BATTERY", NOW))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ASSIGNED);
    }

    @Test
    void aReplacementCandidateIsAcceptedInTheNewAttemptAndAConcurrentOneIsRejected() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);
        List<DispatchRace> races = new ArrayList<>(List.of(abortedRace(order, 0, MISSION, "R-01")));

        DispatchVerdict replacement = arbitration.arbitrateAssignment(order, attempts(1, races.toArray(DispatchRace[]::new)),
                candidate("R-02", OTHER_MISSION, 2), NOW);
        races.add(acceptedRace(order, 1, OTHER_MISSION, "R-02", content(2)));
        DispatchVerdict concurrent = arbitration.arbitrateAssignment(order, attempts(1, races.toArray(DispatchRace[]::new)),
                candidate("R-03", THIRD_MISSION, 3), NOW);

        assertThat(replacement.reply()).isEqualTo(DispatchVerdict.Reply.ACCEPTED);
        assertThat(order.getMissionId()).isEqualTo(OTHER_MISSION);
        assertThat(concurrent.reply()).isEqualTo(DispatchVerdict.Reply.REJECTED);
        assertThat(concurrent.rejectionReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");
    }

    @Test
    void aFreshReplayOfAnAbortedMissionIsRefusedEvenWithIdenticalContent() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);

        assertThatThrownBy(() -> arbitration.arbitrateAssignment(order,
                attempts(1, abortedRace(order, 0, MISSION, "R-01")), candidate("R-01", MISSION, 1), NOW))
                .isInstanceOf(SagaEventRejectedException.class)
                .hasMessageContaining("aborted");
        assertThat(order.getStatus()).isEqualTo(OrderStatus.VALIDATED);
    }

    @Test
    void candidatesAfterExhaustionGetReplacementLimitReached() {
        MedicationOrderEntity order = orderIn(OrderStatus.MANUAL_DELIVERY);
        DispatchAttempts exhausted = attempts(2, abortedRace(order, 0, MISSION, "R-01"),
                abortedRace(order, 1, OTHER_MISSION, "R-02"), abortedRace(order, 2, THIRD_MISSION, "R-03"));

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, exhausted,
                candidate("R-01", UUID.randomUUID().toString(), 4), NOW);

        assertThat(verdict.reply()).isEqualTo(DispatchVerdict.Reply.REJECTED);
        assertThat(verdict.rejectionReason()).isEqualTo("REPLACEMENT_LIMIT_REACHED");
    }

    @Test
    void candidatesAfterAnAbortWithoutReplacementAreNotDispatchable() {
        MedicationOrderEntity order = orderIn(OrderStatus.MANUAL_DELIVERY);

        DispatchVerdict verdict = arbitration.arbitrateAssignment(order, attempts(0, abortedRace(order, 0, MISSION, "R-01")),
                candidate("R-02", OTHER_MISSION, 2), NOW);

        assertThat(verdict.rejectionReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
    }

    @Test
    void theTimeoutOfASupersededAttemptIsIgnoredAndTheReplacementTimeoutWins() {
        MedicationOrderEntity order = orderIn(OrderStatus.VALIDATED);
        DispatchAttempts attempts = attempts(1, abortedRace(order, 0, MISSION, "R-01"));

        DispatchVerdict stale = arbitration.arbitrateTimeout(order, attempts, 0, NOW);
        assertThat(stale.reply()).isEqualTo(DispatchVerdict.Reply.NONE);
        assertThat(stale.step().applied()).isFalse();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.VALIDATED);

        DispatchVerdict current = arbitration.arbitrateTimeout(order, attempts, 1, NOW);
        assertThat(current.reply()).isEqualTo(DispatchVerdict.Reply.TIMED_OUT);
        assertThat(current.winner()).isEqualTo(DispatchRace.Winner.TIMED_OUT);
        assertThat(current.step().stockEffect()).isEqualTo(StockEffect.RELEASE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
    }

    private static DispatchAttempts initial() {
        return new DispatchAttempts(0, List.of());
    }

    private static DispatchAttempts attempts(int current, DispatchRace... races) {
        return new DispatchAttempts(current, List.of(races));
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

    private static DispatchRace acceptedRace(MedicationOrderEntity order, int attempt, String missionId, String robotId,
                                             byte[] semanticFingerprint) {
        return new DispatchRace(order.getId(), attempt, DispatchRace.Winner.ACCEPTED, UUID.randomUUID(), missionId,
                robotId, new byte[32], semanticFingerprint, UUID.randomUUID(), NOW, null, null);
    }

    private static DispatchRace abortedRace(MedicationOrderEntity order, int attempt, String missionId, String robotId) {
        return new DispatchRace(order.getId(), attempt, DispatchRace.Winner.ACCEPTED, UUID.randomUUID(), missionId,
                robotId, new byte[32], content(attempt + 1), UUID.randomUUID(), NOW, UUID.randomUUID(), NOW);
    }

    private static DispatchRace timedOutRace(MedicationOrderEntity order, int attempt) {
        return new DispatchRace(order.getId(), attempt, DispatchRace.Winner.TIMED_OUT, UUID.randomUUID(), null, null,
                null, null, UUID.randomUUID(), NOW, null, null);
    }

    private static MedicationOrderEntity assignedOn(String missionId, String robotId) {
        MedicationOrderEntity order = orderIn(OrderStatus.ASSIGNED);
        order.assignMission(robotId, missionId, 30);
        return order;
    }

    private static MedicationOrderEntity orderIn(OrderStatus status) {
        MedicationOrderEntity order = new MedicationOrderEntity(UUID.randomUUID(), "P-1", "MORPH-10", 2, true,
                "CARDIO-2", "214", "u-nurse", NOW.minusSeconds(60));
        order.setStatus(status);
        return order;
    }
}
