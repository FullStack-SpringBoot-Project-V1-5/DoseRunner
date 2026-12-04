package tn.rnu.eniso.doserunner.dispatch.bo;

import java.util.Collection;
import java.util.Optional;
import java.util.Map;

/** Pure selection SPI, discovered using {@link java.util.ServiceLoader}. */
public interface DispatchStrategy {
    /**
     * Selects a candidate without mutating fleet state; empty means no eligible robot.
     * Pickup coordinates must be nonnegative; candidates and their entries must be nonnull.
     */
    Optional<RobotCandidate> select(Collection<RobotCandidate> candidates, int pickupX, int pickupY);

    /** Existing providers need no workload query and retain their original selection behavior. */
    default boolean requiresWorkload() { return false; }

    /**
     * Counts are an immutable database snapshot of outstanding ASSIGNED missions, not queue depth.
     * Workload-aware providers require a nonnegative count for every candidate; unknown is not zero.
     */
    default Optional<RobotCandidate> select(Collection<RobotCandidate> candidates, int pickupX, int pickupY,
                                            Map<String, Long> assignedMissionCounts) {
        return select(candidates, pickupX, pickupY);
    }
}
