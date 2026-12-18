package tn.rnu.eniso.doserunner.dispatch.strategy.v2;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import tn.rnu.eniso.doserunner.dispatch.bo.*;
import tn.rnu.eniso.doserunner.dispatch.dao.RobotStatus;
import static org.assertj.core.api.Assertions.*;

class LoadAwareStrategyTest {
    final DispatchStrategy strategy = new LoadAwareStrategy();
    RobotCandidate robot(String id, int x, int y, int battery) {
        return new RobotCandidate(id, x, y, battery, RobotStatus.IDLE);
    }
    Optional<RobotCandidate> select(RobotCandidate... robots) {
        return strategy.select(List.of(robots), 0, 0,
                Arrays.stream(robots).collect(java.util.stream.Collectors.toMap(RobotCandidate::id, r -> 0L)));
    }

    @Test void isDiscoveredAsASeparateProvider() {
        assertThat(ServiceLoader.load(DispatchStrategy.class).stream().map(ServiceLoader.Provider::type))
                .containsExactly(LoadAwareStrategy.class);
        assertThat(strategy.requiresWorkload()).isTrue();
    }
    @Test void batteryCanOutweighProximityButDistanceStillMatters() {
        var nearLow = robot("A", 0, 0, 20); // .32
        var fartherFull = robot("B", 5, 0, 100); // .20
        var farFull = robot("C", 20, 0, 100); // .40
        assertThat(select(nearLow, fartherFull)).contains(fartherFull);
        assertThat(select(nearLow, farFull)).contains(nearLow);
    }
    @Test void normalizationDoesNotDependOnFleetMaximumAndUsesManhattan() {
        var near = robot("A", 3, 0, 100);
        var diagonal = robot("B", 2, 2, 100);
        var outlier = robot("C", Integer.MAX_VALUE, Integer.MAX_VALUE, 100);
        assertThat(select(diagonal, near)).contains(near);
        assertThat(select(diagonal, outlier, near)).contains(near);
    }
    @Test void pickupAndLongArithmeticAreRespected() {
        int max = Integer.MAX_VALUE;
        var far = robot("A", 0, 0, 100);
        var atPickup = robot("B", max, max, 20);
        assertThat(strategy.select(List.of(far, atPickup), max, max, Map.of("A", 0L, "B", 0L)))
                .contains(atPickup);
    }
    @Test void equalScoresUseLexicographicIdForEveryInputOrder() {
        var first = robot("R-10", 1, 0, 80); var second = robot("R-2", 0, 1, 80);
        assertThat(select(first, second)).contains(first);
        assertThat(select(second, first)).contains(first);
    }
    @ParameterizedTest @CsvSource({"0,false", "19,false", "20,true", "21,true", "100,true"})
    void batteryBoundary(int battery, boolean expected) {
        assertThat(select(robot("A", 0, 0, battery)).isPresent()).isEqualTo(expected);
    }
    @ParameterizedTest @EnumSource(value = RobotStatus.class, names = {"BUSY", "OFFLINE"})
    void nonIdleNeverEligibleEvenWithZeroOutstanding(RobotStatus status) {
        assertThat(select(new RobotCandidate("A", 0, 0, 100, status))).isEmpty();
    }
    @Test void outstandingWorkGuardsEvenInconsistentIdleState() {
        var busy = robot("A", 0, 0, 100); var free = robot("B", 5, 0, 20);
        assertThat(strategy.select(List.of(busy, free), 0, 0, Map.of("A", Long.MAX_VALUE, "B", 0L)))
                .contains(free);
        assertThat(strategy.select(List.of(busy), 0, 0, Map.of("A", 1L))).isEmpty();
    }
    @Test void emptyAndAllIneligibleAreExplicitAndStateless() {
        assertThat(strategy.select(List.of(), 0, 0, Map.of())).isEmpty();
        var r = robot("A", 0, 0, 20); var fleet = new ArrayList<>(List.of(r));
        var counts = Map.of("A", 0L);
        assertThat(strategy.select(Collections.unmodifiableList(fleet), 0, 0, counts)).contains(r);
        assertThat(fleet).containsExactly(r); assertThat(counts).containsExactly(entry("A", 0L));
        assertThat(select(robot("B", 0, 0, 19))).isEmpty();
    }
    @Test void missingOrNegativeWorkloadNeverBecomesZeroEvenForIneligibleCandidate() {
        var r = robot("A", 0, 0, 0);
        assertThatThrownBy(() -> strategy.select(List.of(r), 0, 0)).hasMessageContaining("requires database");
        assertThatThrownBy(() -> strategy.select(List.of(r), 0, 0, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> strategy.select(List.of(r), 0, 0, Map.of("A", -1L))).isInstanceOf(IllegalArgumentException.class);
        var nullCount = new HashMap<String, Long>(); nullCount.put("A", null);
        assertThatThrownBy(() -> strategy.select(List.of(r), 0, 0, nullCount)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void invalidInputsReject() {
        assertThatThrownBy(() -> strategy.select(null, 0, 0, Map.of())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> strategy.select(Collections.singletonList(null), 0, 0, Map.of())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> strategy.select(List.of(), 0, 0, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> strategy.select(List.of(), -1, 0, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> strategy.select(List.of(), 0, -1, Map.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
