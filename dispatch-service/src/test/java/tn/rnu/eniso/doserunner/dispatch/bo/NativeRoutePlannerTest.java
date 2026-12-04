package tn.rnu.eniso.doserunner.dispatch.bo;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import static org.assertj.core.api.Assertions.*;

class NativeRoutePlannerTest {
    final GridPoint start = new GridPoint(0, 0), goal = new GridPoint(2, 0);

    @Test void validatesDetourAndMapsEndpointsAndEtaWithoutChangingInput() throws Exception {
        var floor = HospitalFloorTest.load(".#" + HospitalFloorTest.openGrid().substring(2));
        int[] output = {0, 0, 0, 1, 1, 1, 2, 1, 2, 0};
        var planner = new NativeRoutePlanner(floor, (w, h, grid, sx, sy, gx, gy) -> {
            assertThat(w).isEqualTo(40); assertThat(h).isEqualTo(25);
            assertThat(grid).hasSize(1000); assertThat(grid[1]).isEqualTo((byte) 1);
            assertThat(new int[]{sx, sy, gx, gy}).containsExactly(0, 0, 2, 0);
            grid[1] = 0;
            return output;
        });
        var route = planner.plan(start, goal);
        assertThat(route.path()).containsExactly(start, new GridPoint(0, 1), new GridPoint(1, 1), new GridPoint(2, 1), goal);
        assertThat(route.etaSeconds()).isEqualTo(4);
        assertThat(route.path().subList(1, route.path().size())).hasSize(4).doesNotContain(start);
        assertThat(floor.isFree(1, 0)).isFalse();
        output[0] = 9; start.setX(3); goal.setX(4);
        assertThat(route.path().getFirst()).isEqualTo(new GridPoint(0, 0));
        assertThat(route.path().getLast()).isEqualTo(new GridPoint(2, 0));
        assertThatThrownBy(() -> route.path().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test void zeroDistanceIsOnePointAndNoWaypoints() throws Exception {
        var planner = new NativeRoutePlanner(HospitalFloorTest.load(HospitalFloorTest.openGrid()),
            (w, h, grid, sx, sy, gx, gy) -> new int[]{sx, sy});
        var route = planner.plan(start, start);
        assertThat(route.path()).containsExactly(start);
        assertThat(route.etaSeconds()).isZero();
        assertThat(route.path().subList(1, route.path().size())).isEmpty();
        var boundary = new GridPoint(39, 24);
        assertThat(planner.plan(boundary, boundary).path()).containsExactly(boundary);
    }

    @Test void rejectsInvalidNativeOutput() throws Exception {
        var floor = HospitalFloorTest.load(HospitalFloorTest.openGrid());
        int[][] invalid = {null, {0}, {1, 0, 2, 0}, {0, 0, 1, 0}, {0, 0, 2, 0},
            {0, 0, 1, 1, 2, 0}, {0, 0, -1, 0, 2, 0}, {0, 0, 40, 0, 2, 0},
            {0, 0, 0, 25, 2, 0}, {0, 0, 1, 0, 0, 0, 1, 0, 2, 0}, new int[2002]};
        for (int[] xy : invalid) {
            var planner = new NativeRoutePlanner(floor, (w, h, grid, sx, sy, gx, gy) -> xy);
            assertThatThrownBy(() -> planner.plan(start, goal))
                .isInstanceOf(NativeRoutePlanner.InvalidNativeRouteException.class);
        }
        var blocked = new NativeRoutePlanner(HospitalFloorTest.load(".#" + HospitalFloorTest.openGrid().substring(2)),
            (w, h, grid, sx, sy, gx, gy) -> new int[]{0, 0, 1, 0, 2, 0});
        assertThatThrownBy(() -> blocked.plan(start, goal)).isInstanceOf(NativeRoutePlanner.InvalidNativeRouteException.class);
    }

    @Test void invalidEndpointsNeverReachBinding() throws Exception {
        var calls = new AtomicInteger();
        var planner = new NativeRoutePlanner(HospitalFloorTest.load(".#" + HospitalFloorTest.openGrid().substring(2)),
            (w, h, grid, sx, sy, gx, gy) -> { calls.incrementAndGet(); return new int[0]; });
        for (var point : new GridPoint[]{null, new GridPoint(-1, 0), new GridPoint(40, 0), new GridPoint(0, 25), new GridPoint(1, 0)}) {
            assertThatThrownBy(() -> planner.plan(start, point)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> planner.plan(point, goal)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(calls).hasValue(0);
    }

    @Test void unreachableAndBindingFailuresNeverFallBack() throws Exception {
        var floor = HospitalFloorTest.load(HospitalFloorTest.openGrid());
        var unreachable = new NativeRoutePlanner(floor, (w, h, grid, sx, sy, gx, gy) -> new int[0]);
        assertThatThrownBy(() -> unreachable.plan(start, goal)).isInstanceOf(IllegalStateException.class).hasMessageContaining("No route");
        var failure = new RuntimeException("synthetic binding failure");
        var broken = new NativeRoutePlanner(floor, (w, h, grid, sx, sy, gx, gy) -> { throw failure; });
        assertThatThrownBy(() -> broken.plan(start, goal)).isSameAs(failure);
    }
}
