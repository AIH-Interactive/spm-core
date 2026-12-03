package dev.spm.core.scene.program;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Migrated from the host {@code SimulationClockTest}: render passes may arrive late or be repeated,
 * and neither may change how many program steps run.
 */
final class BoundedStepClockTest {

    @Test
    void lateWorldOrHudDrawCannotRewindTheAcceptedClock() {
        var clock = new BoundedStepClock();
        List<Long> ids = new ArrayList<>();
        clock.advanceFrame(163.708, (id, t, dt, recover) -> ids.add(id));
        clock.advanceFrame(163.765, (id, t, dt, recover) -> {
            assertFalse(recover);
            ids.add(id);
        });
        clock.advanceFrame(163.758, (id, t, dt, recover) -> fail("a late draw rewound the instance"));
        clock.advanceFrame(163.765, (id, t, dt, recover) -> fail("a repeated draw advanced the instance"));
        clock.advanceFrame(163.808, (id, t, dt, recover) -> {
            assertFalse(recover);
            ids.add(id);
        });
        assertEquals(List.of(0L, 1L, 2L, 3L, 4L, 5L, 6L), ids);
    }

    @Test
    void sameStepsAtEveryRenderRateAndRepeatedDraws() {
        List<Long> reference = replay(60);
        for (int fps : new int[] {15, 30, 144, 240}) {
            assertEquals(reference, replay(fps), "fps=" + fps);
        }
        assertEquals(121, reference.size());
    }

    private static List<Long> replay(int fps) {
        var clock = new BoundedStepClock();
        List<Long> steps = new ArrayList<>();
        for (int frame = 0; frame <= 2 * fps; frame++) {
            double time = (double) frame / fps;
            clock.advance(time, (id, t, dt, recover) -> steps.add(id));
            clock.advance(time, (id, t, dt, recover) -> fail("a duplicate draw advanced the simulation"));
        }
        return steps;
    }

    @Test
    void gapsRecoverOnceWithoutReplayingExternalEvents() {
        var clock = new BoundedStepClock();
        List<Boolean> resets = new ArrayList<>();
        clock.advance(0, (id, t, dt, recover) -> resets.add(recover));
        clock.advance(.1, (id, t, dt, recover) -> resets.add(recover));
        assertEquals(7, resets.size());
        clock.advance(30, (id, t, dt, recover) -> {
            assertTrue(recover);
            assertEquals(0, dt);
            resets.add(recover);
        });
        assertEquals(8, resets.size());
        clock.advance(1, (id, t, dt, recover) -> assertTrue(recover));
    }

    @Test
    void explicitRecoveryMovesTheOriginForwards() {
        var clock = new BoundedStepClock();
        List<Double> times = new ArrayList<>();
        clock.advance(10, (id, t, dt, recover) -> times.add(t));
        clock.recoverOnNextAdvance();
        assertTrue(clock.recoveryPending());
        clock.advance(10.5, (id, t, dt, recover) -> {
            assertTrue(recover);
            assertEquals(0, dt);
            times.add(t);
        });
        assertEquals(List.of(10.0, 10.5), times);
        // The origin moved with the recovery, so the next ordinary advance is a full step.
        clock.advance(10.5 + BoundedStepClock.STEP, (id, t, dt, recover) -> assertFalse(recover));
    }

    @Test
    void interpolationStaysInTheHalfOpenUnitInterval() {
        var clock = new BoundedStepClock();
        clock.advance(0, (id, t, dt, recover) -> { });
        for (double time = 0; time < 1; time += 0.0031) {
            clock.advance(time, (id, t, dt, recover) -> { });
            float interpolation = clock.interpolation();
            assertTrue(interpolation >= 0 && interpolation <= 1, "interpolation=" + interpolation);
        }
    }

    @Test
    void nonFiniteObservationIsIgnoredAndStepPeriodIsValidated() {
        var clock = new BoundedStepClock();
        clock.advance(1, (id, t, dt, recover) -> { });
        long before = clock.stepId();
        clock.advance(Double.NaN, (id, t, dt, recover) -> fail("a non-finite observation stepped"));
        assertEquals(before, clock.stepId());
        assertThrows(IllegalArgumentException.class, () -> new BoundedStepClock(0));
        assertThrows(IllegalArgumentException.class, () -> new BoundedStepClock(-1));
        assertThrows(IllegalArgumentException.class, () -> new BoundedStepClock(Double.POSITIVE_INFINITY));
    }

    @Test
    void customPeriodAdvancesAtItsOwnRate() {
        var clock = new BoundedStepClock(0.1);
        List<Double> times = new ArrayList<>();
        clock.advance(0, (id, t, dt, recover) -> times.add(t));
        clock.advance(0.5, (id, t, dt, recover) -> times.add(t));
        assertEquals(6, times.size());
        for (int index = 0; index < times.size(); index++) {
            assertEquals(index * 0.1, times.get(index), 1e-12);
        }
        assertEquals(0.0f, clock.interpolation(), 1e-6f);
    }
}
