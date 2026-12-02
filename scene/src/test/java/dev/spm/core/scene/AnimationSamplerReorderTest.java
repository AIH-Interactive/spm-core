package dev.spm.core.scene;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Expressing one rotation in another euler order.
 *
 * <p>A Host that receives an XYZ-authored pose and must hand Core a ZYX one used to compose,
 * transpose and re-decompose by hand. {@link AnimationSampler#reorder} is that composition expressed
 * once, so the identity is tested here against the hand-built path it replaces.
 */
final class AnimationSamplerReorderTest {
    private static final AnimationSampler.AxisConvention CONVENTION = AnimationSampler.AxisConvention.POSITIVE_DEGREES;

    private static double[] randomDegrees(Random random) {
        return new double[] {
                random.nextDouble() * 360 - 180,
                random.nextDouble() * 360 - 180,
                random.nextDouble() * 360 - 180
        };
    }
    private static void assertMatrixEquals(double[] expected, double[] actual, double tolerance, String message) {
        for (int index = 0; index < 9; index++) {
            assertEquals(expected[index], actual[index], tolerance, message + " entry " + index);
        }
    }
    /** Reorder written in degrees, which is how a Host holds its authored triples. */
    private static double[] reorderDegrees(double[] degrees, AnimationSampler.EulerOrder from,
                                           AnimationSampler.EulerOrder to) {
        double[] core = AnimationSampler.fromConvention(degrees, CONVENTION);
        return AnimationSampler.toConvention(AnimationSampler.reorder(core, from, to),
                AnimationSampler.AxisConvention.LITERAL, CONVENTION);
    }
    /** An axis rotation built by hand, so the comparison does not reuse the code under test. */
    private static double[] axisMatrix(int axis, double radians) {
        double c = Math.cos(radians), s = Math.sin(radians);
        return switch (axis) {
            case 0 -> new double[] {1, 0, 0, 0, c, -s, 0, s, c};
            case 1 -> new double[] {c, 0, s, 0, 1, 0, -s, 0, c};
            default -> new double[] {c, -s, 0, s, c, 0, 0, 0, 1};
        };
    }
    /** Row-major 3x3 product. */
    private static double[] multiply(double[] a, double[] b) {
        double[] out = new double[9];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                double value = 0;
                for (int k = 0; k < 3; k++) value += a[row * 3 + k] * b[k * 3 + column];
                out[row * 3 + column] = value;
            }
        }
        return out;
    }

    @Test void reorderingToCoreOrderMatchesAHandBuiltRotation() {
        var random = new Random(20261207L);
        for (int round = 0; round < 500; round++) {
            double[] xyz = randomDegrees(random);
            double[] radians = AnimationSampler.fromConvention(xyz, CONVENTION);
            // XYZ means R = Rz * Ry * Rx, built here from three explicit axis matrices.
            double[] reference = multiply(axisMatrix(2, radians[2]),
                    multiply(axisMatrix(1, radians[1]), axisMatrix(0, radians[0])));
            assertMatrixEquals(reference, AnimationSampler.toMatrix(radians, AnimationSampler.EulerOrder.XYZ),
                    1e-12, "the XYZ composition itself, round " + round);
            double[] zyx = AnimationSampler.reorder(radians, AnimationSampler.EulerOrder.XYZ,
                    AnimationSampler.EulerOrder.ZYX);
            assertMatrixEquals(reference, AnimationSampler.toMatrix(zyx, AnimationSampler.EulerOrder.ZYX),
                    1e-9, "the reordered triple must describe the same rotation, round " + round);
        }
    }

    @Test void reorderingPreservesTheRotationInBothDirections() {
        var random = new Random(9L);
        for (int round = 0; round < 500; round++) {
            double[] xyz = randomDegrees(random);
            double[] zyx = reorderDegrees(xyz, AnimationSampler.EulerOrder.XYZ,
                    AnimationSampler.EulerOrder.ZYX);
            double[] coreXyz = AnimationSampler.fromConvention(xyz, CONVENTION);
            double[] coreZyx = AnimationSampler.fromConvention(zyx, CONVENTION);
            assertMatrixEquals(AnimationSampler.toMatrix(coreXyz, AnimationSampler.EulerOrder.XYZ),
                    AnimationSampler.toMatrix(coreZyx, AnimationSampler.EulerOrder.ZYX), 1e-9,
                    "XYZ and ZYX must describe the same rotation, round " + round);
            // And back again.
            double[] back = reorderDegrees(zyx, AnimationSampler.EulerOrder.ZYX,
                    AnimationSampler.EulerOrder.XYZ);
            assertMatrixEquals(AnimationSampler.toMatrix(AnimationSampler.fromConvention(back, CONVENTION),
                            AnimationSampler.EulerOrder.XYZ),
                    AnimationSampler.toMatrix(coreXyz, AnimationSampler.EulerOrder.XYZ), 1e-9,
                    "a round trip returns the same rotation, round " + round);
        }
    }

    @Test void reorderingIntoTheSameOrderIsTheIdentity() {
        double[] euler = {12.5, -40.0, 91.25};
        assertArrayEquals(euler, AnimationSampler.reorder(euler, AnimationSampler.EulerOrder.ZYX,
                AnimationSampler.EulerOrder.ZYX), 0.0);
        assertArrayEquals(euler, AnimationSampler.reorder(euler, AnimationSampler.EulerOrder.XYZ,
                AnimationSampler.EulerOrder.XYZ), 0.0);
        // Degrees in, degrees out, and no order change means the triple is returned unchanged.
        assertArrayEquals(new double[] {12.5, -40.0, 91.25}, reorderDegrees(new double[] {12.5, -40.0, 91.25},
                AnimationSampler.EulerOrder.XYZ, AnimationSampler.EulerOrder.XYZ), 1e-9);
    }

    @Test void reorderingAPureSingleAxisRotationOnlyMovesTheComponent() {
        // A rotation about one axis is the same triple in either order, which pins the semantics.
        double[] degrees = {0, 0, 30};
        double[] zyx = reorderDegrees(degrees, AnimationSampler.EulerOrder.XYZ, AnimationSampler.EulerOrder.ZYX);
        assertEquals(30.0, zyx[2], 1e-9);
        assertEquals(0.0, zyx[0], 1e-9);
        assertEquals(0.0, zyx[1], 1e-9);
        assertMatrixEquals(
                AnimationSampler.toMatrix(AnimationSampler.fromConvention(degrees, CONVENTION),
                        AnimationSampler.EulerOrder.XYZ),
                AnimationSampler.toMatrix(AnimationSampler.fromConvention(zyx, CONVENTION),
                        AnimationSampler.EulerOrder.ZYX), 1e-12, "z-only rotation");
    }

    @Test void gimbalLockUsesTheSameDeterministicRule() {
        for (double y : new double[] {90, -90}) {
            double[] xyz = {25, y, 40};
            double[] zyx = reorderDegrees(xyz, AnimationSampler.EulerOrder.XYZ,
                    AnimationSampler.EulerOrder.ZYX);
            assertMatrixEquals(
                    AnimationSampler.toMatrix(AnimationSampler.fromConvention(xyz, CONVENTION),
                            AnimationSampler.EulerOrder.XYZ),
                    AnimationSampler.toMatrix(AnimationSampler.fromConvention(zyx, CONVENTION),
                            AnimationSampler.EulerOrder.ZYX), 1e-9, "locked at y=" + y);
            // Two runs agree exactly: the locked decomposition is not implementation-defined.
            assertArrayEquals(zyx, reorderDegrees(xyz, AnimationSampler.EulerOrder.XYZ,
                    AnimationSampler.EulerOrder.ZYX), 0.0);
        }
    }

    @Test void theConventionOnlyOverloadKeepsTheOrder() {
        double[] degrees = {30, -20, 10};
        double[] radians = AnimationSampler.toConvention(degrees,
                AnimationSampler.AxisConvention.POSITIVE_DEGREES, AnimationSampler.AxisConvention.LITERAL);
        assertArrayEquals(AnimationSampler.fromConvention(degrees, AnimationSampler.AxisConvention.POSITIVE_DEGREES),
                radians, 1e-12);
        assertArrayEquals(degrees, AnimationSampler.toConvention(radians,
                AnimationSampler.AxisConvention.LITERAL, AnimationSampler.AxisConvention.POSITIVE_DEGREES), 1e-9);
    }

    @Test void malformedInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> AnimationSampler.reorder(new double[2],
                AnimationSampler.EulerOrder.XYZ, AnimationSampler.EulerOrder.ZYX));
        assertThrows(NullPointerException.class, () -> AnimationSampler.reorder(new double[3], null,
                AnimationSampler.EulerOrder.ZYX));
        assertThrows(IllegalArgumentException.class, () -> AnimationSampler.transpose(new double[8]));
    }
}

