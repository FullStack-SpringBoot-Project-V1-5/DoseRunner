package tn.rnu.eniso.doserunner.order.bo;

public record AssignmentCandidate(String robotId, String missionId, int etaSeconds, byte[] semanticFingerprint) {
}
