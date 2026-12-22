package dev.spm.core.parser;

import dev.spm.core.format.cpm.ModernAnimation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Numerical conformance of ModernAnimation curves against the real tom5454 CPM interpolators at commit
 * {@code 8cdeda452a431adf7936911dafc8efdba41ac2e9}. Reference values below were produced only by that
 * upstream code (plus its vendored Apache Commons Math natural cubic spline), never by ModernAnimation.
 *
 * <p>Fixture inputs and reproducing program: {@code spm-core/build/spline-ref/} (build-only scratch,
 * not a committed dependency): {@code upstream/} holds the pinned vendored Commons Math sources and
 * {@code MathHelper.java}, {@code upstream-run/src/} the pinned interpolator sources,
 * {@code src/GenGolden.java} emits these vectors ({@code golden.txt} is its output). The upstream tree
 * was taken from the GitHub API blob contents of that commit; {@code src/RealRef.java} runs a wider
 * randomized comparison with the same compiled upstream classes (no Commons Math jar on its classpath).
 *
 * <p>Tolerances reflect two deliberate differences from upstream that this test pins as accepted:
 * NON-spline curves upstream keep their frame table and sin weight in {@code float}, whereas
 * ModernAnimation keeps them in {@code double}, so they agree only to float rounding of the magnitude
 * involved (budgets below: 1e-6 for the fixed vectors, relative 1e-6 in the random sweep run recorded
 * in the audit report). Spline curves agree to double rounding (<= 1e-14 absolute in the sweep).
 */
class ModernSplineConformanceTest {
    private static final double SPLINE_EPS = 1e-13;
    private static final double CURVE_EPS = 1e-6;

    /** [interpolation, frames, operand, rotation, upstream value] emitted by GenGolden from real upstream. */
    private static final Object[][] NATURAL = {
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 0.0, false, 0.0},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 0.25, false, -1.5739710506844244},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 0.5, false, -1.4629670736219014},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 0.73, false, -0.47742852341842400},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 1.0, false, 1.0},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 1.37, false, 2.4870167276359600},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 2.0, false, 4.0},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 2.999999, false, 8.9999899165938770},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 3.0, false, 9.0},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 4.0, false, 16.0},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 0.5, true, -0.83180100239292010},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 0.73, true, -0.15875537449864100},
        {"POLY_LOOP", new float[]{0, 1, 4, 9, 16}, 3.0, true, 2.7168146928204138},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 0.0, false, 0.0},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 0.25, false, 0.10312500000000000},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 0.5, false, 0.28653846153846150},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 0.73, false, 0.54892069230769220},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 1.0, false, 1.0},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 1.37, false, 1.8991461076923080},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 2.0, false, 4.0},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 2.999999, false, 8.9999929282080050},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 3.0, false, 9.0},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 4.0, false, 16.0},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 0.5, true, 0.15966645052810446},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 0.73, true, 0.42333262604876000},
        {"POLY_SINGLE", new float[]{0, 1, 4, 9, 16}, 3.0, true, 2.7168146928204138},
        // asymmetric 6-frame data, every authored frame plus both wrap rows
        {"POLY_LOOP", new float[]{3, -2, 7, 1, 8, -4}, 0.0, false, 3.0},
        {"POLY_LOOP", new float[]{3, -2, 7, 1, 8, -4}, 0.5, false, 0.27806956964233764},
        {"POLY_LOOP", new float[]{3, -2, 7, 1, 8, -4}, 1.0, false, -2.0},
        {"POLY_LOOP", new float[]{3, -2, 7, 1, 8, -4}, 2.0, false, 7.0},
        {"POLY_LOOP", new float[]{3, -2, 7, 1, 8, -4}, 3.0, false, 1.0},
        {"POLY_LOOP", new float[]{3, -2, 7, 1, 8, -4}, 4.0, false, 8.0},
        {"POLY_LOOP", new float[]{3, -2, 7, 1, 8, -4}, 5.0, false, -4.0},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 0.0, false, 3.0},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 0.5, false, -0.69701133631054590},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 1.0, false, -2.0},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 2.0, false, 7.0},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 3.0, false, 1.0},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 4.0, false, 8.0},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 5.0, false, -4.0},
        {"POLY_SINGLE", new float[]{3, -2, 7, 1, 8, -4}, 6.0, false, -3.9999999999999982},
    };

    @Test void naturalCubicSplineMatchesUpstreamCommonsMath() {
        for (Object[] row : NATURAL) {
            String type = (String) row[0];
            float[] frames = (float[]) row[1];
            double operand = (Double) row[2];
            boolean rotation = (Boolean) row[3];
            double expected = (Double) row[4];
            assertEquals(expected, ModernAnimation.apply(frames, type, operand, rotation), SPLINE_EPS,
                    type + " frames=" + frames.length + " operand=" + operand + " rotation=" + rotation);
        }
    }

    @Test void loopSplineWrapsTwoPeriodsAndSingleHoldsBothEnds() {
        float[] five = {0, 1, 4, 9, 16};
        // Loop spline constructed on knots -2..7 from rows [9,16,0,1,4,9,16,0,1,4]: the wrapped rows are real
        // samples of one global natural cubic. Node values repeat (0 at operands 0, 5; 1 at 1, 6; 4 at 2, 7;
        // 9 at 3, -2; 16 at 4, -1), but between those knots the second period continues the same polynomial.
        assertEquals(8.3649001109877900, ModernAnimation.apply(five, "POLY_LOOP", -0.5, false), SPLINE_EPS);
        assertEquals(-1.5248057713651510, ModernAnimation.apply(five, "POLY_LOOP", 5.5, false), SPLINE_EPS);
        assertEquals(0.0, ModernAnimation.apply(five, "POLY_LOOP", 5.0, false), SPLINE_EPS);
        assertEquals(0.0, ModernAnimation.apply(five, "POLY_LOOP", 0.0, false), SPLINE_EPS);
        assertEquals(1.0, ModernAnimation.apply(five, "POLY_LOOP", 6.0, false), SPLINE_EPS);
        assertEquals(4.0, ModernAnimation.apply(five, "POLY_LOOP", 7.0, false), SPLINE_EPS);
        assertEquals(-7.0393294797835040, ModernAnimation.apply(five, "POLY_LOOP", 5.5, true), SPLINE_EPS);
        assertEquals(-5.2831853071795860, ModernAnimation.apply(five, "POLY_LOOP", 6.0, true), SPLINE_EPS);
        // Single: authored frames sit at operands 0..4, the spline window is -1..5 with held end rows, so
        // operand 5.0 is still a valid query returning the last authored frame rather than looping to 0.
        assertEquals(0.0, ModernAnimation.apply(five, "POLY_SINGLE", -1.0, false), SPLINE_EPS);
        assertEquals(-0.053846153846153850, ModernAnimation.apply(five, "POLY_SINGLE", -0.5, false), SPLINE_EPS);
        assertEquals(0.28653846153846150, ModernAnimation.apply(five, "POLY_SINGLE", 0.5, false), SPLINE_EPS);
        assertEquals(6.0826923076923080, ModernAnimation.apply(five, "POLY_SINGLE", 2.5, false), SPLINE_EPS);
        assertEquals(16.0, ModernAnimation.apply(five, "POLY_SINGLE", 4.0, false), SPLINE_EPS);
        assertEquals(16.0, ModernAnimation.apply(five, "POLY_SINGLE", 5.0, false), SPLINE_EPS);
        assertEquals(0.28653846153846150, ModernAnimation.apply(five, "POLY_SINGLE", -1.0 + 1.5, false), SPLINE_EPS);
        assertNotEquals(ModernAnimation.apply(five, "POLY_LOOP", 0.5, false),
                ModernAnimation.apply(five, "POLY_SINGLE", 0.5, false), 1e-3, "different extrapolation constructions");
        // Degenerate frame counts keep upstream's held-row meanings rather than producing NaN.
        assertEquals(5.0, ModernAnimation.apply(new float[]{5.0f}, "POLY_SINGLE", 1.0, false), SPLINE_EPS);
        assertEquals(5.0, ModernAnimation.apply(new float[]{5.0f}, "POLY_SINGLE", 0.9999999999999999, false), SPLINE_EPS);
    }

    /**
     * Regression for the operand {@code Math.nextDown(n)} with POLY_SINGLE. Before the fix, spline()
     * computed floor(operand - offset) on the shifted operand, and for offset -1 the last valid operand
     * rounded up to interval n-1, reading past the end of the second-derivative array. Upstream returns
     * the held last row; the interval now snaps against the actual knot positions.
     */
    @Test void singleSplineAtOperandJustBelowFrameCountStaysInBounds() {
        float[][] fixtures = {
            {-7.4670577f, -7.828503f, 0.23480293f, -8.047883f},
            {3, -2, 7, 1, 8, -4},
            {2.727133f, -2.3903496f},
            {5.0f},
            {1.5f, 2.75f, -0.5f, 3.125f, 0.0f, 4.25f, 9.5f}
        };
        // fixture 0 is queried as a rotation channel (unwrap setup), the others as plain channels; GenGolden/ExtraGolden.
        double[] upstream = {-8.0478830337524410, -4.0000000000000036, -2.3903496265411380, 5.0, 9.5000000000000020};
        for (int i = 0; i < fixtures.length; i++) {
            float[] raw = fixtures[i];
            double nearEnd = Math.nextDown((double) raw.length);
            boolean rotate = i == 0;
            double actual = assertDoesNotThrow(() -> ModernAnimation.apply(raw, "POLY_SINGLE", nearEnd, rotate));
            assertEquals(upstream[i], actual, SPLINE_EPS, "fixture " + i + " operand " + nearEnd);
            assertEquals(raw[raw.length - 1], actual, SPLINE_EPS, "held last authored row");
        }
    }

    /** [interpolation, frames, operand, rotation, upstream value] from GenGolden for the non-spline curves. */
    private static final Object[][] OTHER = {
        {"LINEAR_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, false, 3.1415925025939940},
        {"LINEAR_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, true, -1.0430812835693360e-07},
        {"LINEAR_LOOP", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 0.5, true, 6.2831850051879880},
        {"LINEAR_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, false, 0.55000001192092900},
        {"LINEAR_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, true, 0.55000001192092900},
        {"LINEAR_LOOP", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 1.5, true, 6.0315923690795900},
        {"LINEAR_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, false, 1.0},
        {"LINEAR_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, true, 1.0},
        {"LINEAR_LOOP", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 2.0, true, 5.8800001144409180},
        {"LINEAR_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, false, 3.9019906520843506},
        {"LINEAR_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, true, 6.2581853866577150},
        {"LINEAR_SINGLE", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 0.5, true, 0.024999924004077910},
        {"LINEAR_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, false, 0.21250000596046448},
        {"LINEAR_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, true, 6.4956855773925780},
        {"LINEAR_SINGLE", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 1.5, true, -0.13789832592010498},
        {"LINEAR_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, false, 0.55000001192092900},
        {"LINEAR_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, true, 6.8331851959228520},
        {"LINEAR_SINGLE", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 2.0, true, -0.25159269571304320},
        {"TRIG_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, false, 1.8817238807678223},
        {"TRIG_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, true, 0.041421286761760710},
        {"TRIG_LOOP", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 0.5, true, 6.2417640686035160},
        {"TRIG_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, false, 0.73639607429504400},
        {"TRIG_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, true, 0.73639607429504400},
        {"TRIG_LOOP", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 1.5, true, 5.9688010215759280},
        {"TRIG_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, false, 1.0},
        {"TRIG_LOOP", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, true, 1.0},
        {"TRIG_LOOP", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 2.0, true, 5.8800001144409180},
        {"TRIG_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, false, 2.8035483360290527},
        {"TRIG_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, true, 6.2942991256713870},
        {"TRIG_SINGLE", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 0.5, true, -0.011114165186882019},
        {"TRIG_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, false, 0.27558130025863650},
        {"TRIG_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, true, 6.5587668418884280},
        {"TRIG_SINGLE", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 1.5, true, -0.15914866328239440},
        {"TRIG_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, false, 0.73639607429504400},
        {"TRIG_SINGLE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, true, 7.0195817947387695},
        {"TRIG_SINGLE", new float[]{0.1f, 6.183185f, 5.88f, 5.8f}, 2.0, true, -0.31438437104225160},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, false, 6.1831851005554200},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 0.5, true, 6.1831851005554200},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.0, false, 0.10000000149011612},
        // Step keeps raw frames (the setup operator is never invoked): truncation, not floor.
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, false, 0.10000000149011612},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 1.5, true, 0.10000000149011612},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, false, 1.0},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 2.0, true, 1.0},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 3.0, false, 2.0},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 4.5, false, 6.1831851005554200},
        {"NO_INTERPOLATE", new float[]{6.183185f, 0.1f, 1.0f, 2.0f}, 4.5, true, 6.1831851005554200},
    };

    @Test void linearTrigAndStepCurvesMatchUpstreamWithinFloatRounding() {
        for (Object[] row : OTHER) {
            String type = (String) row[0];
            float[] frames = (float[]) row[1];
            double operand = (Double) row[2];
            boolean rotation = (Boolean) row[3];
            double expected = (Double) row[4];
            double actual = ModernAnimation.apply(frames, type, operand, rotation);
            assertEquals(expected, actual, CURVE_EPS, type + " operand=" + operand + " rotation=" + rotation);
        }
    }

    /** [interpolation, frames, raw value for rotation=false, unwrapped value for rotation=true], upstream. */
    private static final Object[][] SEAMS = {
        {"POLY_LOOP", new float[]{0.2f, 7.0f, 13.5f, 19.0f}, 0.5, true, -0.71112677903480300},
        {"POLY_LOOP", new float[]{0.2f, 7.0f, 13.5f, 19.0f}, 2.0, true, 0.93362938564082750},
        {"POLY_LOOP", new float[]{19.0f, 13.5f, 7.0f, 0.2f}, 0.5, true, 20.554844564044476},
        {"POLY_LOOP", new float[]{19.0f, 13.5f, 7.0f, 0.2f}, 2.0, true, 19.566370614359172},
        {"POLY_LOOP", new float[]{1.0f, 7.2831855f, 13.566371f}, 1.0, true, 1.0000001748455603},
        {"POLY_LOOP", new float[]{1.0f, 7.2831855f, 13.566371f}, 1.5, true, 1.7964604381196982},
        {"POLY_SINGLE", new float[]{0.2f, 7.0f, 13.5f, 19.0f}, 0.5, true, 0.41886376236366635},
        {"POLY_SINGLE", new float[]{0.2f, 7.0f, 13.5f, 19.0f}, 2.0, true, 0.93362938564082750},
        {"POLY_SINGLE", new float[]{19.0f, 13.5f, 7.0f, 0.2f}, 0.5, true, 19.405478344448430},
        {"POLY_SINGLE", new float[]{19.0f, 13.5f, 7.0f, 0.2f}, 2.0, true, 19.566370614359172},
        {"POLY_SINGLE", new float[]{1.0f, 7.2831855f, 13.566371f}, 1.0, true, 1.0000001748455603},
        {"POLY_SINGLE", new float[]{1.0f, 7.2831855f, 13.566371f}, 1.5, true, 1.0000002786601117},
        {"LINEAR_LOOP", new float[]{0.2f, 7.0f, 13.5f, 19.0f}, 0.5, true, 0.45840734243392944},
        {"LINEAR_LOOP", new float[]{19.0f, 13.5f, 7.0f, 0.2f}, 0.5, true, 19.391593933105470},
        {"LINEAR_LOOP", new float[]{1.0f, 7.2831855f, 13.566371f}, 1.0, true, 1.0000001192092896},
        {"LINEAR_LOOP", new float[]{1.0f, 7.2831855f, 13.566371f}, 1.5, true, 1.0000002384185790},
    };

    @Test void rotationUnwrapMatchesUpstreamAcrossSeamsReverseSeamsAndMultiTurnWinding() {
        for (Object[] row : SEAMS) {
            String type = (String) row[0];
            float[] frames = (float[]) row[1];
            double operand = (Double) row[2];
            boolean rotation = (Boolean) row[3];
            double expected = (Double) row[4];
            boolean spline = type.startsWith("POLY");
            assertEquals(expected, ModernAnimation.apply(frames, type, operand, rotation),
                    spline ? SPLINE_EPS : CURVE_EPS,
                    type + " frames=" + java.util.Arrays.toString(frames) + " operand=" + operand + " rotation=" + rotation);
        }
    }

    /** [interpolation, frames, operand, rotation, upstream value] from ExtraGolden: identical raw frames. */
    private static final Object[][] ROTATION_FLAG = {
        {"POLY_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, false, 1.7764946675226887},
        {"POLY_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, true, 0.21163401904958667},
        {"POLY_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, false, 7.2831854820251465},
        {"POLY_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, true, 1.0000001748455603},
        {"POLY_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, false, 12.814158617610662},
        {"POLY_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, true, 1.7964604381196982},
        {"POLY_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, false, 3.5525441020727158},
        {"POLY_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, true, 1.0000000710310089},
        {"POLY_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, false, 7.2831854820251465},
        {"POLY_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, true, 1.0000001748455603},
        {"POLY_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, false, 11.013826861977577},
        {"POLY_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, true, 1.0000002786601117},
        {"LINEAR_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, false, 4.1415929794311520},
        {"LINEAR_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, true, 1.0},
        {"LINEAR_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, false, 10.424777984619140},
        {"LINEAR_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, true, 1.0000002384185790},
        {"LINEAR_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, false, 3.0943951606750490},
        {"LINEAR_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, true, 1.0000000000000000},
        {"LINEAR_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, false, 5.1887903213500980},
        {"LINEAR_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, true, 1.0000001192092896},
        {"TRIG_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, false, 5.4428830146789550},
        {"TRIG_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, true, 1.0000001192092896},
        {"TRIG_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, false, 7.2831854820251465},
        {"TRIG_LOOP", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, true, 1.0000001192092896},
        {"TRIG_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, false, 4.1415929794311520},
        {"TRIG_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, true, 1.0},
        {"TRIG_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, false, 6.4413986206054690},
        {"TRIG_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, true, 1.0000001192092896},
        {"TRIG_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, false, 7.2831854820251465},
        {"TRIG_SINGLE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, true, 1.0000001192092896},
        {"NO_INTERPOLATE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, false, 1.0},
        {"NO_INTERPOLATE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 0.5, true, 1.0},
        {"NO_INTERPOLATE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, false, 7.2831854820251465},
        {"NO_INTERPOLATE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.0, true, 7.2831854820251465},
        {"NO_INTERPOLATE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, false, 7.2831854820251465},
        {"NO_INTERPOLATE", new float[]{1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI}, 1.5, true, 7.2831854820251465},
    };

    @Test void rotationUnwrapAndIdentitySetupMatchUpstream() {
        // Same raw frames queried with the unwrap operator (rotation channel) and with the identity operator
        // (every other channel). Orthographic samples differing by exactly 2π still land on another unwrap branch:
        // the rotation interpolator is stateful and prefetches rows during init, as upstream does.
        for (Object[] row : ROTATION_FLAG) {
            String type = (String) row[0];
            float[] frames = (float[]) row[1];
            double operand = (Double) row[2];
            boolean rotation = (Boolean) row[3];
            double expected = (Double) row[4];
            boolean spline = type.startsWith("POLY");
            assertEquals(expected, ModernAnimation.apply(frames, type, operand, rotation),
                    spline ? SPLINE_EPS : CURVE_EPS,
                    type + " operand=" + operand + " rotation=" + rotation);
        }
        float[] periodic = {1.0f, 1.0f + 2 * (float) Math.PI, 1.0f + 4 * (float) Math.PI};
        double plain = ModernAnimation.apply(periodic, "POLY_LOOP", 0.5, false);
        double rotated = ModernAnimation.apply(periodic, "POLY_LOOP", 0.5, true);
        assertNotEquals(plain, rotated, 1e-3, "rotation-only setup must change the branch");
        assertEquals(1.7764946675226887, plain, SPLINE_EPS);
        assertEquals(0.21163401904958667, rotated, SPLINE_EPS);
    }

    @Test void outOfDomainBehaviourIsPinnedAsKnownDifference() {
        float[] five = {0, 1, 4, 9, 16};
        // Upstream Commons Math PolynomialSplineFunction.value throws when operand < offset or > offset + count - 1:
        //   POLY_LOOP knots -2..7, POLY_SINGLE knots -1..5. ModernAnimation instead clamps to the end interval,
        // which continues the end cubic polynomial outside the knot window (not a held value).
        // This is outside the legal Animation.animate range (step in [0, frames)); it is recorded, not changed.
        assertEquals(-1.4629670736219014, ModernAnimation.apply(five, "POLY_LOOP", 0.5, false), SPLINE_EPS);
        assertTrue(Double.isFinite(ModernAnimation.apply(five, "POLY_LOOP", 7.5, false)));
        assertNotEquals(16.0, ModernAnimation.apply(five, "POLY_LOOP", 9.0, false), 1e-6,
                "clamped spline extrapolates the end cubic, unlike upstream's OutOfRangeException");
        assertTrue(Double.isFinite(ModernAnimation.apply(five, "POLY_SINGLE", 5.5, false)));
        assertTrue(Double.isFinite(ModernAnimation.apply(five, "POLY_SINGLE", -3.0, false)));
        // Upstream's vendored PolynomialSplineFunction throws java.lang.RuntimeException("out of range: " + v)
        // through applyAsDouble; Apache Commons Math 3.6.1's PolynomialSplineFunction throws OutOfRangeException.
    }
}
