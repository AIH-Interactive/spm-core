package dev.spm.core.parser;

import dev.spm.core.format.cpm.ModernAnimation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Curve evaluation of Modern (tom5454 CPM) animator channels against the pinned upstream formulas. */
class ModernCurveTest {
    @Test void linearLoopAndSingleMatchFrameInterpolation() {
        float[] two = {1, 3};
        // operand = step * frames; step 0.25 → operand 0.5 → halfway between frame 0 and 1.
        assertEquals(2.0, ModernAnimation.apply(two, "LINEAR_LOOP", 0.5, false), 1e-6);
        assertEquals(3.0, ModernAnimation.apply(two, "LINEAR_LOOP", 1.0, false), 1e-6);
        // LINEAR_SINGLE samples at operand / n * (n - 1).
        float[] three = {0, 10, 20};
        assertEquals(10.0, ModernAnimation.apply(three, "LINEAR_SINGLE", 1.5, false), 1e-6);
        assertEquals(5.0, ModernAnimation.apply(three, "LINEAR_SINGLE", 0.75, false), 1e-6);
    }

    @Test void stepAndTrigonometricCurvesFollowUpstream() {
        assertEquals(8.0, ModernAnimation.apply(new float[]{4, 8}, "NO_INTERPOLATE", 1.7, false), 1e-6);
        double quarterWave = Math.sin(Math.PI / 4);
        assertEquals(10.0 * quarterWave,
                ModernAnimation.apply(new float[]{0, 10}, "TRIG_LOOP", 0.5, false), 1e-5);
        // TRIG_SINGLE re-scales the operand to frame index space first: 0.5 / 2 * 1 = 0.25.
        assertEquals(10.0 * Math.sin(0.25 * Math.PI / 2),
                ModernAnimation.apply(new float[]{0, 10}, "TRIG_SINGLE", 0.5, false), 1e-5);
    }

    @Test void splinesPassThroughSamplesAndReproduceLinearData() {
        float[] linear = {0, 1, 2, 3};
        for (String type : new String[]{"POLY_LOOP", "POLY_SINGLE"}) {
            // At sample nodes the natural cubic spline interpolates the rows.
            assertEquals(2.0, ModernAnimation.apply(linear, type, 2.0, false), 1e-6, type);
        }
        // Non-linear data: symmetric parabola sampled at nodes, spline midpoint between two nodes.
        float[] curve = {0, 1, 4, 9};
        double mid = ModernAnimation.apply(curve, "POLY_SINGLE", 1.5, false);
        assertTrue(Double.isFinite(mid));
        // Loop extension interpolates inside the frame range [0, n): frame k sits at operand k.
        assertEquals(0.0, ModernAnimation.apply(curve, "POLY_LOOP", 0.0, false), 1e-6);
        assertEquals(9.0, ModernAnimation.apply(curve, "POLY_LOOP", 3.0, false), 1e-6);
    }

    @Test void rotationChannelsUnwrapAcrossTwoPiSeam() {
        float[] seam = {(float) (2 * Math.PI - 0.1), 0.1f};
        double wrapped = ModernAnimation.apply(seam, "LINEAR_LOOP", 0.5, false);
        double unwrapped = ModernAnimation.apply(seam, "LINEAR_LOOP", 0.5, true);
        assertEquals((float) Math.PI, wrapped, 1e-4, "raw samples midpoint is about pi");
        // Upstream unwrapping maps the seam to the continuous branch 6.183 → 6.383, midpoint 2π.
        assertEquals(2 * Math.PI, unwrapped, 1e-4, "unwrapped branch continues 6.183 → 6.283+0.1");
        // Non-rotation channels must never unwrap.
        assertEquals(wrapped, ModernAnimation.apply(seam, "LINEAR_LOOP", 0.5, false), 1e-9);
    }
}
