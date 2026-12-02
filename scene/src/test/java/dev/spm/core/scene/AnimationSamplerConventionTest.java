package dev.spm.core.scene;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The inverse direction of the axis conventions.
 *
 * <p>A Host that writes a pose back into its own authoring format needs "Core rotation -> my units",
 * which is the opposite of {@link AnimationSampler#convert}. Core composes {@code Rx*Ry*Rz}, so the
 * decomposition is fixed here instead of being reinvented per Host, and gimbal lock has one
 * deterministic answer rather than an implementation-defined one.
 */
final class AnimationSamplerConventionTest {
    private static final AnimationSampler.AxisConvention[] CONVENTIONS = {
            AnimationSampler.AxisConvention.LITERAL,
            AnimationSampler.AxisConvention.POSITIVE_DEGREES,
            AnimationSampler.AxisConvention.YSM_DEGREES
    };

    private static double[] randomEuler(Random random) {
        return new double[] {
                (random.nextDouble() * 2 - 1) * Math.PI,
                (random.nextDouble() * 2 - 1) * Math.PI,
                (random.nextDouble() * 2 - 1) * Math.PI
        };
    }
    private static void assertMatrixEquals(double[] expected, double[] actual, double tolerance, String message) {
        for (int index = 0; index < 9; index++) {
            assertEquals(expected[index], actual[index], tolerance, message + " entry " + index);
        }
    }

    @Test void randomRotationsRoundTripThroughEveryConvention() {
        var random = new Random(20261206L);
        for (int round = 0; round < 500; round++) {
            double[] euler = randomEuler(random);
            double[] matrix = AnimationSampler.toMatrix(euler);
            for (var convention : CONVENTIONS) {
                double[] authored = AnimationSampler.toConvention(matrix, convention);
                double[] recovered = AnimationSampler.fromConvention(authored, convention);
                assertMatrixEquals(matrix, AnimationSampler.toMatrix(recovered), 1e-6,
                        convention + " round " + round);
            }
        }
    }

    @Test void gimbalLockHasOneDeterministicDecomposition() {
        for (double y : new double[] {Math.PI / 2, -Math.PI / 2}) {
            for (double x : new double[] {0.3, -1.1}) {
                for (double z : new double[] {0.7, -2.2}) {
                    double[] matrix = AnimationSampler.toMatrix(new double[] {x, y, z});
                    double[] decomposed = AnimationSampler.fromMatrix(matrix);
                    assertEquals(0.0, decomposed[0], 0.0, "x is pinned to zero at the lock");
                    assertEquals(y, decomposed[1], 1e-9, "y carries the lock");
                    // Whatever z was authored, the recovered triple reproduces the same matrix.
                    assertMatrixEquals(matrix, AnimationSampler.toMatrix(decomposed), 1e-6,
                            "locked at y=" + y + " x=" + x + " z=" + z);
                    // Two decompositions of the same locked matrix agree exactly.
                    assertArrayEquals(decomposed, AnimationSampler.fromMatrix(matrix.clone()), 0.0);
                }
            }
        }
    }

    @Test void theInverseAgreesWithTheForwardConvertPerAxis() {
        // `convert` turns authored units into Core radians; `toConvention` turns a Core rotation back.
        double[] core = {Math.toRadians(30), Math.toRadians(-20), Math.toRadians(10)};
        double[] matrix = AnimationSampler.toMatrix(core);
        double[] ysm = AnimationSampler.toConvention(matrix, AnimationSampler.AxisConvention.YSM_DEGREES);
        for (int axis = 0; axis < 3; axis++) {
            assertEquals(AnimationSampler.convert(ysm[axis], AnimationSampler.AxisConvention.YSM_DEGREES, axis),
                    core[axis], 1e-9, "axis " + axis);
        }
        double[] positive = AnimationSampler.toConvention(matrix, AnimationSampler.AxisConvention.POSITIVE_DEGREES);
        for (int axis = 0; axis < 3; axis++) {
            assertEquals(AnimationSampler.convert(positive[axis], AnimationSampler.AxisConvention.POSITIVE_DEGREES, axis),
                    core[axis], 1e-9, "axis " + axis);
        }
        double[] literal = AnimationSampler.toConvention(matrix, AnimationSampler.AxisConvention.LITERAL);
        assertArrayEquals(core, literal, 1e-9, "LITERAL keeps Core radians");
    }

    @Test void authoredTriplesRoundTripThroughTheInverseIncludingSigns() {
        var random = new Random(4L);
        for (int round = 0; round < 200; round++) {
            double[] authored = {
                    random.nextDouble() * 360 - 180,
                    random.nextDouble() * 360 - 180,
                    random.nextDouble() * 360 - 180
            };
            for (var convention : CONVENTIONS) {
                double[] core = AnimationSampler.fromConvention(authored, convention);
                double[] matrix = AnimationSampler.toMatrix(core);
                double[] back = AnimationSampler.toConvention(matrix, convention);
                // Euler triples are unique only modulo a full turn, so the matrix is the comparison.
                assertMatrixEquals(matrix, AnimationSampler.toMatrix(AnimationSampler.fromConvention(back, convention)),
                        1e-9, convention + " round " + round);
            }
        }
    }

    @Test void malformedInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> AnimationSampler.toMatrix(new double[2]));
        assertThrows(IllegalArgumentException.class, () -> AnimationSampler.fromMatrix(new double[8]));
        assertThrows(IllegalArgumentException.class, () -> AnimationSampler.fromConvention(new double[2],
                AnimationSampler.AxisConvention.LITERAL));
        assertThrows(NullPointerException.class, () -> AnimationSampler.toConvention(new double[9], null));
    }
}

