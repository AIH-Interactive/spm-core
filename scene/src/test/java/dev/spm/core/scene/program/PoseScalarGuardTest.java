package dev.spm.core.scene.program;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Migrated from the host {@code PoseValueCacheTest} + {@code EvaluationHealth} contract: a failed
 * source keeps the last accepted triple while healthy sources keep updating, and the returned
 * scratch never aliases the committed history.
 */
final class PoseScalarGuardTest {

    @Test
    void badSourceKeepsLastValueWhileHealthySourcesContinue() {
        var source = new PoseScalarGuard(0, 0, 0);
        assertArrayEquals(new float[] {1, 2, 3}, source.sample(() -> new float[] {1, 2, 3}));
        assertFalse(source.rejected());

        assertArrayEquals(new float[] {1, 2, 3}, source.sample(() -> new float[] {Float.NaN, 9, 8}));
        assertTrue(source.rejected());

        assertArrayEquals(new float[] {1, 2, 3}, source.sample(() -> {
            throw new IllegalArgumentException("bad expression");
        }));
        assertTrue(source.rejected());

        assertArrayEquals(new float[] {1, 2, 3}, source.sample(() -> {
            PoseScalarGuard.invalid();
            return new float[] {0, 0, 0};
        }));
        assertTrue(source.rejected());

        assertArrayEquals(new float[] {4, 5, 6}, source.sample(() -> new float[] {4, 5, 6}));
        assertFalse(source.rejected());
    }

    @Test
    void returnedScratchCannotPolluteHistory() {
        var guard = new PoseScalarGuard(1, 1, 1);
        float[] scratch = guard.sample(() -> new float[] {2, 2, 2});
        scratch[0] = Float.NaN;
        scratch[1] = -7;
        scratch[2] = 99;
        assertArrayEquals(new float[] {2, 2, 2}, guard.sample(() -> new float[] {Float.NaN, 0, 0}));
        assertArrayEquals(new float[] {2, 2, 2}, guard.committed());
        assertEquals(2f, guard.x());
        assertEquals(2f, guard.y());
        assertEquals(2f, guard.z());
    }

    @Test
    void committedIsACopyWhileTheSamplingScratchIsReused() {
        var guard = new PoseScalarGuard(0, 0, 0);
        float[] first = guard.sample(() -> new float[] {1, 2, 3});
        float[] second = guard.sample(() -> new float[] {4, 5, 6});
        assertSame(first, second, "sampling reuses one scratch array");
        assertArrayEquals(new float[] {4, 5, 6}, second);
        float[] copy = guard.committed();
        copy[0] = -1;
        assertArrayEquals(new float[] {4, 5, 6}, guard.committed());
    }

    @Test
    void shortOrNullArraysAreRejectedWithoutTouchingHistory() {
        var guard = new PoseScalarGuard(3, 4, 5);
        assertArrayEquals(new float[] {3, 4, 5}, guard.sample(() -> new float[] {9, 9}));
        assertTrue(guard.rejected());
        assertArrayEquals(new float[] {3, 4, 5}, guard.sample(() -> null));
        assertTrue(guard.rejected());
    }

    @Test
    void healthSequenceIsThreadIsolated() throws Exception {
        long before = PoseScalarGuard.sequence();
        AtomicLong observed = new AtomicLong(-1);
        Thread worker = new Thread(() -> {
            PoseScalarGuard.invalid();
            observed.set(PoseScalarGuard.sequence());
        });
        worker.start();
        worker.join();
        assertEquals(before + 1, observed.get(), "the worker owns its own counter");
        assertEquals(before, PoseScalarGuard.sequence(), "the worker cannot invalidate this thread");
    }
}
