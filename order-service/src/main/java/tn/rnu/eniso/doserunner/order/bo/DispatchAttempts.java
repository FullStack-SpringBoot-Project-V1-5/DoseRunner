package tn.rnu.eniso.doserunner.order.bo;

import tn.rnu.eniso.doserunner.order.dao.DispatchRace;

import java.util.List;
import java.util.Optional;

public record DispatchAttempts(int current, List<DispatchRace> races) {

    public static final int LAST_ATTEMPT = 2;

    public DispatchAttempts {
        if (current < 0 || current > LAST_ATTEMPT) {
            throw new IllegalArgumentException("dispatch attempt " + current + " is outside 0.." + LAST_ATTEMPT);
        }
        races = List.copyOf(races);
    }

    public Optional<DispatchRace> race(int attempt) {
        return races.stream().filter(race -> race.attempt() == attempt).findFirst();
    }

    public Optional<DispatchRace> currentRace() {
        return race(current);
    }

    public Optional<DispatchRace> acceptanceOf(String missionId) {
        return races.stream().filter(race -> missionId.equals(race.missionId())).findFirst();
    }

    public boolean replacementsLeft() {
        return current < LAST_ATTEMPT;
    }

    public boolean exhausted() {
        return !replacementsLeft() && currentRace().map(DispatchRace::aborted).orElse(false);
    }
}
