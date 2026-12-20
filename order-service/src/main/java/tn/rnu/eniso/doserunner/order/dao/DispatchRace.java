package tn.rnu.eniso.doserunner.order.dao;

import java.time.Instant;
import java.util.UUID;

public record DispatchRace(UUID orderId, int attempt, Winner winner, UUID causeEventId, String missionId,
                           String robotId, byte[] assignmentFingerprint, byte[] assignmentSemanticFingerprint,
                           UUID decisionEventId, Instant decidedAt, UUID abortedByEventId, Instant abortedAt) {

    public enum Winner { ACCEPTED, TIMED_OUT }

    public boolean aborted() {
        return abortedByEventId != null;
    }
}
