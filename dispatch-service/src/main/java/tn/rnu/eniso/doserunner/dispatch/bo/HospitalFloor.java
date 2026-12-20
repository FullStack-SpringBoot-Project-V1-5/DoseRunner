package tn.rnu.eniso.doserunner.dispatch.bo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;

/** Immutable static occupancy grid; coordinates follow the frozen GridPoint contract. */
public final class HospitalFloor {
    public static final int WIDTH = 40;
    public static final int HEIGHT = 25;
    public static final int CELLS = WIDTH * HEIGHT;
    private final byte[] occupancy;

    private HospitalFloor(byte[] occupancy) { this.occupancy = occupancy; }

    /** Accept LF or CRLF and one optional final newline. The caller owns the stream. */
    public static HospitalFloor load(InputStream input) throws IOException {
        int maxBytes = (WIDTH + 2) * HEIGHT;
        byte[] bytes = input.readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) throw new IllegalArgumentException("Floor file is too large");
        String[] rows = new String(bytes, StandardCharsets.US_ASCII).split("\r?\n", -1);
        int count = rows.length - (rows[rows.length - 1].isEmpty() ? 1 : 0);
        if (count != HEIGHT) throw new IllegalArgumentException("Floor must have exactly 25 rows");
        byte[] grid = new byte[CELLS];
        for (int y = 0; y < HEIGHT; y++) {
            if (rows[y].length() != WIDTH) throw new IllegalArgumentException("Floor row must have exactly 40 columns: " + y);
            for (int x = 0; x < WIDTH; x++) {
                char cell = rows[y].charAt(x);
                if (cell != '.' && cell != '#') throw new IllegalArgumentException("Invalid floor character at " + x + "," + y);
                grid[y * WIDTH + x] = (byte) (cell == '#' ? 1 : 0);
            }
        }
        return new HospitalFloor(grid);
    }

    public boolean isFree(int x, int y) {
        return x >= 0 && x < WIDTH && y >= 0 && y < HEIGHT && occupancy[y * WIDTH + x] == 0;
    }

    public byte[] occupancy() { return occupancy.clone(); }

    /** Check the configured pharmacy and agreed delivery points before enabling native routing. */
    public void validateReachable(GridPoint pharmacy, List<GridPoint> destinations) {
        if (pharmacy == null || !isFree(pharmacy.getX(), pharmacy.getY()))
            throw new IllegalArgumentException("Pharmacy must be a free cell in the floor");
        boolean[] reached = new boolean[CELLS];
        var queue = new ArrayDeque<Integer>();
        int start = pharmacy.getY() * WIDTH + pharmacy.getX();
        reached[start] = true;
        queue.add(start);
        int[] dx = {1, -1, 0, 0}, dy = {0, 0, 1, -1};
        while (!queue.isEmpty()) {
            int cell = queue.remove();
            for (int k = 0; k < dx.length; k++) {
                int x = cell % WIDTH + dx[k], y = cell / WIDTH + dy[k];
                if (isFree(x, y) && !reached[y * WIDTH + x]) {
                    reached[y * WIDTH + x] = true;
                    queue.add(y * WIDTH + x);
                }
            }
        }
        for (var point : destinations) {
            if (point == null || !isFree(point.getX(), point.getY()) || !reached[point.getY() * WIDTH + point.getX()])
                throw new IllegalArgumentException("Delivery point must be free and reachable from pharmacy: " + point);
        }
    }
}
