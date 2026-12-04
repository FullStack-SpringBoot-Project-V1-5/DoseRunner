package tn.rnu.eniso.doserunner.dispatch.bo;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;

/** Inactive adapter: no Spring bean until Chouket supplies and verifies the real FFM binding. */
public final class NativeRoutePlanner implements RoutePlanner {
    /** Proposed plain-Java boundary: trimmed x,y pairs; empty means no path; native failures throw. */
    @FunctionalInterface
    public interface Binding {
        int[] route(int width, int height, byte[] grid, int sx, int sy, int gx, int gy);
    }

    /** Binding defects must not be reported as invalid client input or a domain precondition. */
    public static final class InvalidNativeRouteException extends RuntimeException {
        private InvalidNativeRouteException() { super("Native binding returned an invalid route"); }
    }

    private final HospitalFloor floor;
    private final Binding binding;

    public NativeRoutePlanner(HospitalFloor floor, Binding binding) {
        this.floor = Objects.requireNonNull(floor, "floor");
        this.binding = Objects.requireNonNull(binding, "binding");
    }

    @Override
    public Route plan(GridPoint pharmacy, GridPoint destination) {
        if (pharmacy == null || destination == null || !floor.isFree(pharmacy.getX(), pharmacy.getY())
                || !floor.isFree(destination.getX(), destination.getY()))
            throw new IllegalArgumentException("Route endpoints must be free cells in the floor");
        int sx = pharmacy.getX(), sy = pharmacy.getY(), gx = destination.getX(), gy = destination.getY();
        int[] xy = binding.route(HospitalFloor.WIDTH, HospitalFloor.HEIGHT, floor.occupancy(), sx, sy, gx, gy);
        if (xy == null || xy.length % 2 != 0 || xy.length > 2 * HospitalFloor.CELLS)
            throw new InvalidNativeRouteException();
        if (xy.length == 0) throw new IllegalStateException("No route to destination");
        if (xy[0] != sx || xy[1] != sy || xy[xy.length - 2] != gx || xy[xy.length - 1] != gy)
            throw new InvalidNativeRouteException();
        var path = new ArrayList<GridPoint>(xy.length / 2);
        boolean[] visited = new boolean[HospitalFloor.CELLS];
        for (int i = 0; i < xy.length; i += 2) {
            int x = xy[i], y = xy[i + 1];
            if (!floor.isFree(x, y) || visited[y * HospitalFloor.WIDTH + x]
                    || (i > 0 && Math.abs((long) x - xy[i - 2]) + Math.abs((long) y - xy[i - 1]) != 1))
                throw new InvalidNativeRouteException();
            visited[y * HospitalFloor.WIDTH + x] = true;
            path.add(new GridPoint(x, y));
        }
        return new Route(List.copyOf(path), path.size() - 1);
    }
}
