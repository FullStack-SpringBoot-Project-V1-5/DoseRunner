package tn.rnu.eniso.doserunner.nativelib;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArenaLifetimeTest {

    @Test
    void aSegmentThatEscapesItsArenaCannotBeReadAfterTheArenaCloses() {
        MemorySegment escaped;
        try (Arena arena = Arena.ofConfined()) {
            escaped = arena.allocate(ValueLayout.JAVA_INT);
            escaped.set(ValueLayout.JAVA_INT, 0, 42);
            assertThat(escaped.get(ValueLayout.JAVA_INT, 0)).isEqualTo(42);
        }

        assertThat(escaped.scope().isAlive()).isFalse();
        assertThatThrownBy(() -> escaped.get(ValueLayout.JAVA_INT, 0)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aConfinedSegmentCannotBeUsedFromAnotherThread() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocate(ValueLayout.JAVA_INT);

            assertThatThrownBy(() -> CompletableFuture.runAsync(() -> segment.get(ValueLayout.JAVA_INT, 0)).get())
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(WrongThreadException.class);
        }
    }

    @Test
    void readingPastTheEndOfASegmentIsRefused() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocate(ValueLayout.JAVA_INT);

            assertThatThrownBy(() -> segment.get(ValueLayout.JAVA_INT, 4)).isInstanceOf(IndexOutOfBoundsException.class);
        }
    }
}
