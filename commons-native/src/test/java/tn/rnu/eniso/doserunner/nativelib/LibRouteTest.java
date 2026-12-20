package tn.rnu.eniso.doserunner.nativelib;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LibRouteTest {

    static LibRoute libRoute;

    @BeforeAll
    static void load() {
        try {
            libRoute = LibRoute.get();
        } catch (IllegalStateException missingLibrary) {
            if ("true".equals(System.getenv("DOSERUNNER_NATIVE_REQUIRED"))) {
                throw missingLibrary;
            }
            assumeTrue(false, "libroute not on the library path: " + missingLibrary.getMessage());
        }
    }

    private static final int W = 5;
    private static final int H = 5;

    private static byte[] wallWithBottomGap() {
        byte[] grid = new byte[W * H];
        for (int y = 0; y < H - 1; y++) grid[y * W + 2] = 1;
        return grid;
    }

    @Test
    void bufferRouteDetoursAroundTheWall() {
        int[] path = libRoute.route(W, H, wallWithBottomGap(), 0, 0, 4, 0);

        assertThat(path).hasSize(2 * 13);
        assertContiguousOnFreeCells(path, wallWithBottomGap(), 0, 0, 4, 0);
    }

    @Test
    void upcallRouteAsksJavaForCellsAndMatchesTheBufferRoute() {
        byte[] grid = wallWithBottomGap();
        AtomicInteger calls = new AtomicInteger();
        Set<Integer> asked = new HashSet<>();

        int[] path = libRoute.route(W, H, (x, y) -> {
            calls.incrementAndGet();
            asked.add(y * W + x);
            return grid[y * W + x] != 0;
        }, 0, 0, 4, 0);

        assertThat(path).containsExactly(libRoute.route(W, H, grid, 0, 0, 4, 0));
        assertThat(calls.get()).isPositive().isEqualTo(asked.size());
    }

    @Test
    void unreachableGoalIsAnEmptyPath() {
        byte[] grid = new byte[3 * 3];
        for (int y = 0; y < 3; y++) grid[y * 3 + 1] = 1;

        assertThat(libRoute.route(3, 3, grid, 0, 0, 2, 2)).isEmpty();
        assertThat(libRoute.route(3, 3, (x, y) -> x == 1, 0, 0, 2, 2)).isEmpty();
    }

    @Test
    void invalidArgumentsAreRejectedNotCrashed() {
        assertThatThrownBy(() -> libRoute.route(W, H, wallWithBottomGap(), 2, 0, 4, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> libRoute.route(W, H, wallWithBottomGap(), 0, 0, 9, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> libRoute.route(W, H, new byte[3], 0, 0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void exceptionInsideTheUpcallSurfacesInJavaInsteadOfCrashingTheJvm() {
        assertThatThrownBy(() -> libRoute.route(W, H, (x, y) -> {
            if (x == 1) throw new IllegalStateException("map service down");
            return false;
        }, 0, 0, 4, 0)).isInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("map service down");
    }

    private static void assertContiguousOnFreeCells(int[] xy, byte[] grid, int sx, int sy, int gx, int gy) {
        assertThat(xy[0]).isEqualTo(sx);
        assertThat(xy[1]).isEqualTo(sy);
        assertThat(xy[xy.length - 2]).isEqualTo(gx);
        assertThat(xy[xy.length - 1]).isEqualTo(gy);
        for (int i = 0; i < xy.length; i += 2) {
            assertThat(grid[xy[i + 1] * W + xy[i]]).isZero();
            if (i > 0) assertThat(Math.abs(xy[i] - xy[i - 2]) + Math.abs(xy[i + 1] - xy[i - 1])).isEqualTo(1);
        }
    }

    @Test
    void concurrentCallsKeepBuffersAndUpcallsIndependent() throws Exception {
        byte[] grid = wallWithBottomGap();
        int[] expected = libRoute.route(W, H, grid, 0, 0, 4, 0);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var calls = new java.util.ArrayList<java.util.concurrent.Future<int[]>>();
            for (int i = 0; i < 16; i++) calls.add(executor.submit(() ->
                    libRoute.route(W, H, (x, y) -> grid[y * W + x] != 0, 0, 0, 4, 0)));
            for (var call : calls) assertThat(call.get(5, java.util.concurrent.TimeUnit.SECONDS)).containsExactly(expected);
        }
    }
}
