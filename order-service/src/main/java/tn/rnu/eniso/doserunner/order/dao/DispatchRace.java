package tn.rnu.eniso.doserunner.order.dao;

import java.time.Instant;
import java.util.UUID;

public record DispatchRace(UUID orderId, Winner winner, UUID causeEventId, String missionId, String robotId,
                           byte[] assignmentFingerprint, UUID decisionEventId, Instant decidedAt) {

    public enum Winner {
        ACCEPTED,
        TIMED_OUT
    }

    public boolean accepted(String candidateMissionId, String candidateRobotId) {
        return winner == Winner.ACCEPTED && missionId.equals(candidateMissionId) && robotId.equals(candidateRobotId);
    }
}
