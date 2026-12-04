package tn.rnu.eniso.doserunner.dispatch.strategy.v2;

import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import tn.rnu.eniso.doserunner.dispatch.bo.DispatchStrategy;
import tn.rnu.eniso.doserunner.dispatch.bo.RobotCandidate;
import tn.rnu.eniso.doserunner.dispatch.dao.RobotStatus;

/** Conservative v2: outstanding-work guard, then normalized distance/battery score. */
public final class LoadAwareStrategy implements DispatchStrategy {
    @Override public boolean requiresWorkload() { return true; }

    @Override
    public Optional<RobotCandidate> select(Collection<RobotCandidate> candidates, int pickupX, int pickupY) {
        throw new IllegalArgumentException("LoadAwareStrategy requires database outstanding-mission counts");
    }

    @Override
    public Optional<RobotCandidate> select(Collection<RobotCandidate> candidates, int pickupX, int pickupY,
                                            Map<String, Long> assignedMissionCounts) {
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(assignedMissionCounts, "assignedMissionCounts");
        if (pickupX < 0 || pickupY < 0) throw new IllegalArgumentException("Pickup coordinates must be nonnegative");
        return candidates.stream()
                .map(candidate -> {
                    Objects.requireNonNull(candidate, "candidate");
                    Long count = assignedMissionCounts.get(candidate.id());
                    if (count == null || count < 0)
                        throw new IllegalArgumentException("Missing or negative outstanding-mission count for " + candidate.id());
                    return candidate;
                })
                .filter(candidate -> candidate.status() == RobotStatus.IDLE && candidate.battery() >= 20
                        && assignedMissionCounts.get(candidate.id()) == 0L)
                .min(Comparator.comparingDouble((RobotCandidate candidate) -> score(candidate, pickupX, pickupY))
                        .thenComparing(RobotCandidate::id));
    }

    private double score(RobotCandidate candidate, int pickupX, int pickupY) {
        long distance = Math.abs((long) candidate.x() - pickupX) + Math.abs((long) candidate.y() - pickupY);
        return 0.60 * (distance / (distance + 10.0)) + 0.40 * ((100 - candidate.battery()) / 100.0);
    }
}
