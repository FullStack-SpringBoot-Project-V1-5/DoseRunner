package tn.rnu.eniso.doserunner.order.dao;

import java.time.Instant;
import java.util.UUID;

public record DispatchRace(UUID orderId, Winner winner, UUID causeEventId, String missionId, String robotId,
                           byte[] assignmentFingerprint, byte[] assignmentSemanticFingerprint, UUID decisionEventId,
                           Instant decidedAt) {

    public enum Winner {
        ACCEPTED,
        TIMED_OUT
    }
}
