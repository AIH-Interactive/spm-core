package dev.spm.core.scene;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Randomised agreement between the shared curve and an independently written reference.
 *
 * <p>The four libraries now call one implementation, so a test that only compared them with each
 * other would compare the implementation with itself. The reference below re-derives the segment
 * choice from the key list with its own loop and clamps its own endpoints; only the interpolation
 * formula is shared by definition, because that formula <em>is</em> the authored semantics.
 */
final class AnimationSamplerConsistencyTest {
    /** Independent reference: linear scan, explicit endpoint handling, no shared code. */
    private static double[] reference(double[] times, double[] values, boolean[] step, double time, double[] out) {
        int n = times.length;
        if (time <= times[0]) { out[0] = values[0]; out[1] = values[1]; out[2] = values[2]; return out; }
        if (time >= times[n - 1]) {
            out[0] = values[(n - 1) * 3]; out[1] = values[(n - 1) * 3 + 1]; out[2] = values[(n - 1) * 3 + 2];
            return out;
        }
        int left = 0;
        for (int index = 0; index < n - 1; index++) {
            if (times[index] <= time && time < times[index + 1]) { left = index; break; }
        }
        int right = left + 1;
        if (step[left] || times[right] == times[left]) {
            out[0] = values[left * 3]; out[1] = values[left * 3 + 1]; out[2] = values[left * 3 + 2];
            return out;
        }
        double u = (time - times[left]) / (times[right] - times[left]);
        for (int axis = 0; axis < 3; axis++) {
            double a = values[left * 3 + axis], b = values[right * 3 + axis];
            out[axis] = a + (b - a) * u;
        }
        return out;
    }
    private static AnimationSampler.Track track(double[] times, double[] values, boolean[] step) {
        return new AnimationSampler.Track() {
            @Override public int keyCount() { return times.length; }
            @Override public double keyTime(int key) { return times[key]; }
            @Override public AnimationSampler.Interpolation interpolation(int key) {
                return step[key] ? AnimationSampler.Interpolation.STEP : AnimationSampler.Interpolation.LINEAR;
            }
            @Override public double component(int key, int axis) { return values[key * 3 + axis]; }
        };
    }

    @Test void randomKeySetsMatchTheReferenceForLinearAndStepSegments() {
        var random = new Random(20261202L);
        for (int round = 0; round < 200; round++) {
            int count = 1 + random.nextInt(6);
            double[] times = new double[count];
            double[] values = new double[count * 3];
            boolean[] step = new boolean[count];
            double time = 0.0;
            for (int index = 0; index < count; index++) {
                time += random.nextDouble() * 0.5 + 0.01;
                times[index] = time;
                for (int axis = 0; axis < 3; axis++) values[index * 3 + axis] = random.nextDouble() * 200 - 100;
                step[index] = random.nextInt(4) == 0;
            }
            var track = track(times, values, step);
            for (int sample = 0; sample < 12; sample++) {
                double at = random.nextDouble() * (times[count - 1] + 0.4) - 0.2;
                double[] expected = reference(times, values, step, at, new double[3]);
                double[] actual = AnimationSampler.sample(track, at, AnimationSampler.SamplingProfile.CARDINAL);
                assertArrayEquals(expected, actual, 1e-12,
                        "round " + round + " at " + at + " keys " + Arrays.toString(times));
            }
            // Exactly on each key is the case a normalised-u implementation gets wrong most often.
            for (int index = 0; index < count; index++) {
                double[] expected = reference(times, values, step, times[index], new double[3]);
                double[] actual = AnimationSampler.sample(track, times[index], AnimationSampler.SamplingProfile.CARDINAL);
                assertArrayEquals(expected, actual, 1e-12, "key " + index + " of " + Arrays.toString(times));
            }
        }
    }

    @Test void leftKeyMatchesALinearScanOnRandomKeys() {
        var random = new Random(7L);
        for (int round = 0; round < 100; round++) {
            int count = 1 + random.nextInt(10);
            double[] times = new double[count];
            double value = 0;
            for (int index = 0; index < count; index++) {
                value += random.nextDouble() * 0.3 + 0.001;
                times[index] = value;
            }
            for (int sample = 0; sample < 20; sample++) {
                double at = random.nextDouble() * (value + 1.0) - 0.5;
                int expected = 0;
                for (int index = 0; index < count; index++) if (times[index] <= at) expected = index;
                assertEquals(expected, AnimationSampler.leftKey(times, count, at),
                        "at " + at + " keys " + Arrays.toString(times));
            }
        }
    }

    @Test void theUniformProfilesAreTheSameCurveWrittenTwice() {
        // Expanding both forms shows they are algebraically identical: the historical YSM profile
        // differs from the cardinal one only in how a caller resolves the neighbouring keys, which is
        // why unifying them changed no number. This test pins that identity.
        var random = new Random(11L);
        double[] before = new double[3], left = new double[3], right = new double[3], after = new double[3];
        double[] cardinal = new double[3], historical = new double[3];
        for (int round = 0; round < 500; round++) {
            for (int axis = 0; axis < 3; axis++) {
                before[axis] = random.nextDouble() * 100;
                left[axis] = random.nextDouble() * 100;
                right[axis] = random.nextDouble() * 100;
                after[axis] = random.nextDouble() * 100;
            }
            double u = 0.05 + random.nextDouble() * 0.9;
            AnimationSampler.interpolate(AnimationSampler.Interpolation.CATMULL_ROM,
                    AnimationSampler.SamplingProfile.CARDINAL, u, u, 0, 0, 1, 2, before, left, right, after, cardinal);
            AnimationSampler.interpolate(AnimationSampler.Interpolation.CATMULL_ROM,
                    AnimationSampler.SamplingProfile.HISTORICAL_YSM, u, u, 0, 0, 1, 2, before, left, right, after, historical);
            assertArrayEquals(cardinal, historical, 1e-12, "round " + round + " u=" + u);
        }
    }

    @Test void theNonUniformProfileDivergesOnlyWhenKeySpacingIsUneven() {
        double[] before = {0, 0, 0}, left = {10, 10, 10}, right = {20, 20, 20}, after = {80, 80, 80};
        double[] uniform = new double[3], uneven = new double[3], cardinal = new double[3];
        // Evenly spaced keys reduce Barry-Goldman to the cardinal curve.
        AnimationSampler.interpolate(AnimationSampler.Interpolation.CATMULL_ROM,
                AnimationSampler.SamplingProfile.CARDINAL, 0.25, 0.25, -1, 0, 1, 2,
                before, left, right, after, cardinal);
        AnimationSampler.interpolate(AnimationSampler.Interpolation.CATMULL_ROM,
                AnimationSampler.SamplingProfile.NON_UNIFORM, 0.25, 0.25, -1, 0, 1, 2,
                before, left, right, after, uniform);
        assertArrayEquals(cardinal, uniform, 1e-12, "uniform spacing is the cardinal curve");
        // Unevenly spaced keys do not: that is exactly what the profile exists for.
        AnimationSampler.interpolate(AnimationSampler.Interpolation.CATMULL_ROM,
                AnimationSampler.SamplingProfile.NON_UNIFORM, 0.25, 0.25, -1, 0, 1, 4,
                before, left, right, after, uneven);
        assertNotEquals(cardinal[0], uneven[0], "uneven spacing changes the tangent scaling");
    }}

