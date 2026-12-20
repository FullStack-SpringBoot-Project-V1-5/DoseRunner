package tn.rnu.eniso.doserunner.nativelib;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * libroute (A* in C) through FFM. {@link #route(int, int, CellPredicate, int, int, int, int)} passes a Java
 * predicate as an upcall stub, so the native search asks Java whether each cell it reaches is blocked.
 *
 * <p>Returned paths are {@code x0, y0, x1, y1, ...} from start to goal; an empty array means no path exists.
 * Native buffers and the upcall stub live in a confined arena closed before the call returns.
 */
public final class LibRoute {

    public static final String LIBRARY_PROPERTY = "doserunner.route.lib";
    public static final String DEFAULT_LIBRARY = "libroute.so";

    private static final int NO_PATH = 0;
    private static final int ERR_ARGS = -1;
    private static final int ERR_TOO_LONG = -2;
    private static final int ERR_NOMEM = -3;

    private static final FunctionDescriptor BLOCKED = FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT);
    private static final MethodHandle ASK;

    static {
        try {
            ASK = MethodHandles.lookup().findStatic(LibRoute.class, "ask",
                    MethodType.methodType(int.class, Upcall.class, int.class, int.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static volatile LibRoute instance;

    private final Linker linker = Linker.nativeLinker();
    private final MethodHandle routeGrid;
    private final MethodHandle routeCallback;
    private final String library;

    @FunctionalInterface
    public interface CellPredicate {
        boolean blocked(int x, int y);
    }

    private LibRoute(String library) {
        this.library = library;
        SymbolLookup lib = SymbolLookup.libraryLookup(library, Arena.global());
        routeGrid = linker.downcallHandle(find(lib, "route"), FunctionDescriptor.of(JAVA_INT,
                JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT));
        routeCallback = linker.downcallHandle(find(lib, "route_cb"), FunctionDescriptor.of(JAVA_INT,
                JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT));
    }

    public static LibRoute get() {
        LibRoute r = instance;
        if (r == null) {
            synchronized (LibRoute.class) {
                r = instance;
                if (r == null) {
                    String name = System.getProperty(LIBRARY_PROPERTY, DEFAULT_LIBRARY);
                    try {
                        r = new LibRoute(name);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalStateException("Cannot load " + name + " (build native/ with make, put it"
                                + " on the library path, or set -D" + LIBRARY_PROPERTY + "=<path>)", e);
                    }
                    instance = r;
                }
            }
        }
        return r;
    }

    public String library() {
        return library;
    }

    public int[] route(int width, int height, byte[] grid, int sx, int sy, int gx, int gy) {
        Objects.requireNonNull(grid, "grid");
        if (width <= 0 || height <= 0 || grid.length != (long) width * height) {
            throw new IllegalArgumentException("grid must hold width * height cells");
        }
        int capacity = width * height;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cells = arena.allocate(grid.length);
            MemorySegment.copy(grid, 0, cells, JAVA_BYTE, 0, grid.length);
            MemorySegment out = arena.allocate(JAVA_INT, 2L * capacity);
            int rc = (int) routeGrid.invokeExact(width, height, cells, sx, sy, gx, gy, out, capacity);
            return result(rc, out);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public int[] route(int width, int height, CellPredicate blocked, int sx, int sy, int gx, int gy) {
        Objects.requireNonNull(blocked, "blocked");
        if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE / 2) {
            throw new IllegalArgumentException("invalid grid size");
        }
        int capacity = width * height;
        Upcall upcall = new Upcall(blocked);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment stub = linker.upcallStub(ASK.bindTo(upcall), BLOCKED, arena);
            MemorySegment out = arena.allocate(JAVA_INT, 2L * capacity);
            int rc = (int) routeCallback.invokeExact(width, height, stub, sx, sy, gx, gy, out, capacity);
            if (upcall.failure != null) {
                throw new IllegalStateException("cell predicate failed during native route", upcall.failure);
            }
            return result(rc, out);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    private static int[] result(int rc, MemorySegment out) {
        return switch (rc) {
            case NO_PATH -> new int[0];
            case ERR_ARGS -> throw new IllegalArgumentException("libroute rejected the arguments (size, bounds or"
                    + " blocked start/goal)");
            case ERR_TOO_LONG -> throw new IllegalStateException("libroute path longer than the grid");
            case ERR_NOMEM -> throw new IllegalStateException("libroute could not allocate memory");
            default -> {
                if (rc < 0) throw new IllegalStateException("libroute returned unknown code " + rc);
                yield out.asSlice(0, 2L * rc * Integer.BYTES).toArray(JAVA_INT);
            }
        };
    }

    private static int ask(Upcall upcall, int x, int y) {
        if (upcall.failure != null) {
            return 1;
        }
        try {
            return upcall.predicate.blocked(x, y) ? 1 : 0;
        } catch (Throwable t) {
            upcall.failure = t;
            return 1;
        }
    }

    private static final class Upcall {
        private final CellPredicate predicate;
        private Throwable failure;

        private Upcall(CellPredicate predicate) {
            this.predicate = predicate;
        }
    }

    private static MemorySegment find(SymbolLookup lib, String symbol) {
        return lib.find(symbol).orElseThrow(() -> new IllegalStateException("symbol not found in libroute: " + symbol));
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException re) return re;
        if (t instanceof Error e) throw e;
        return new IllegalStateException(t);
    }
}
