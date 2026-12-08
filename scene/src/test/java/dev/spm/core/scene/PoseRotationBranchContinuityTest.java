package dev.spm.core.scene;

import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the branch alignment of {@link PoseRotation#blend}: the ZYX re-decomposition of a blended
 * quaternion returns the flipped Euler branch whenever {@code |pitch| > PI/2}
 * ({@code (x,y,z)} and {@code (x+PI, PI-y, z+PI)} are the same rotation), and the mixer adds Euler
 * components linearly, so a fade whose endpoints sit on the un-flipped branch used to jump to the
 * flipped one mid-transition. Every case here is pure numbers on a three-element rotation array.
 */
class PoseRotationBranchContinuityTest {
    private static final double PI = Math.PI;

    private static float[] rotation(double x, double y, double z) {
        return new float[]{(float) x, (float) y, (float) z};
    }

    private static float[] blend(float[] start, float[] end, double alpha) {
        float[] out = new float[3];
        PoseRotation.blend(start, end, 0, alpha, out);
        return out;
    }

    /** Independent reference: the same nlerp the production path performs, kept in double. */
    private static double[] referenceQuaternion(float[] start, float[] end, double alpha) {
        double[] a = quaternion(start), b = quaternion(end);
        double dot = 0;
        for (int i = 0; i < 4; i++) dot += a[i] * b[i];
        double sign = dot < 0 ? -1 : 1, norm = 0;
        double[] q = new double[4];
        for (int i = 0; i < 4; i++) { q[i] = a[i] * (1 - alpha) + b[i] * alpha * sign; norm += q[i] * q[i]; }
        norm = Math.sqrt(norm);
        for (int i = 0; i < 4; i++) q[i] /= norm;
        return q;
    }

    private static double[] quaternion(float[] euler) {
        double x = euler[0] / 2.0, y = euler[1] / 2.0, z = euler[2] / 2.0;
        double cx = Math.cos(x), sx = Math.sin(x), cy = Math.cos(y), sy = Math.sin(y), cz = Math.cos(z), sz = Math.sin(z);
        return new double[]{cz * cy * sx - sz * sy * cx, cz * sy * cx + sz * cy * sx, sz * cy * cx - cz * sy * sx, cz * cy * cx + sz * sy * sx};
    }

    /** {@code Rz(z) * Ry(y) * Rx(x)}, the convention the production quaternion helper encodes. */
    private static double[][] matrixOfEuler(double[] euler) {
        double x = euler[0], y = euler[1], z = euler[2];
        double cx = Math.cos(x), sx = Math.sin(x), cy = Math.cos(y), sy = Math.sin(y), cz = Math.cos(z), sz = Math.sin(z);
        double[][] rx = {{1, 0, 0}, {0, cx, -sx}, {0, sx, cx}};
        double[][] ry = {{cy, 0, sy}, {0, 1, 0}, {-sy, 0, cy}};
        double[][] rz = {{cz, -sz, 0}, {sz, cz, 0}, {0, 0, 1}};
        return multiply(rz, multiply(ry, rx));
    }

    private static double[][] matrixOfQuaternion(double[] q) {
        double x = q[0], y = q[1], z = q[2], w = q[3];
        return new double[][]{
                {1 - 2 * (y * y + z * z), 2 * (x * y - w * z), 2 * (x * z + w * y)},
                {2 * (x * y + w * z), 1 - 2 * (x * x + z * z), 2 * (y * z - w * x)},
                {2 * (x * z - w * y), 2 * (y * z + w * x), 1 - 2 * (x * x + y * y)}};
    }

    private static double[][] multiply(double[][] a, double[][] b) {
        double[][] out = new double[3][3];
        for (int row = 0; row < 3; row++)
            for (int column = 0; column < 3; column++)
                for (int k = 0; k < 3; k++) out[row][column] += a[row][k] * b[k][column];
        return out;
    }

    private static double matrixDistance(double[][] a, double[][] b) {
        double worst = 0;
        for (int row = 0; row < 3; row++)
            for (int column = 0; column < 3; column++) worst = Math.max(worst, Math.abs(a[row][column] - b[row][column]));
        return worst;
    }

    /** The blended triple must represent the rotation the quaternion blend actually produced. */
    private static double rotationError(float[] start, float[] end, double alpha, float[] out) {
        double[] produced = new double[]{out[0], out[1], out[2]};
        return matrixDistance(matrixOfEuler(produced), matrixOfQuaternion(referenceQuaternion(start, end, alpha)));
    }

    @Test
    void identicalPoseBeyondTheHalfPitchBranchNeverLeavesItsEndpoint() {
        float[] pose = rotation(0, 2.0, 0);
        double worst = 0;
        for (int i = 1; i < 20; i++) {
            double alpha = i * 0.05;
            float[] out = blend(pose, pose, alpha);
            for (int axis = 0; axis < 3; axis++) worst = Math.max(worst, Math.abs(out[axis] - pose[axis]));
        }
        float[] midpoint = blend(pose, pose, 0.5);
        System.out.printf("[identical (0,2.0,0)] worst component drift=%.3e midpoint=%s%n", worst, java.util.Arrays.toString(midpoint));
        assertTrue(worst < 1e-4, "identical inputs must never leave their own branch; worst drift=" + worst);
        assertArrayEquals(pose, midpoint, 1e-4f);
    }

    @Test
    void endpointShortCircuitsKeepReturningTheirInputVerbatim() {
        float[] start = rotation(3.0, 2.0, -3.0);
        float[] end = rotation(-3.0, 2.5, 3.0);
        assertArrayEquals(start, blend(start, end, 0), 0f);
        assertArrayEquals(start, blend(start, end, -0.25), 0f);
        assertArrayEquals(end, blend(start, end, 1), 0f);
        assertArrayEquals(end, blend(start, end, 1.25), 0f);
    }

    @Test
    void adjacentAlphasStayContinuousForEveryComponent() {
        float[][] pairs = {
                {0f, 2.0f, 0f, 0f, 2.0f, 0f},
                {0f, 2.0f, 0f, 0f, 2.5f, 0f},
                {3.0f, 2.0f, -3.0f, -3.0f, 2.5f, 3.0f}};
        for (float[] pair : pairs) {
            float[] start = new float[]{pair[0], pair[1], pair[2]};
            float[] end = new float[]{pair[3], pair[4], pair[5]};
            double worst = 0;
            int worstAxis = -1;
            double worstAlpha = -1;
            float[] previous = blend(start, end, 0.05);
            for (int i = 0; i < 17; i++) {
                double alpha = 0.1 + i * 0.05;
                float[] out = blend(start, end, alpha);
                for (int axis = 0; axis < 3; axis++) {
                    double step = Math.abs(out[axis] - previous[axis]);
                    if (step > worst) { worst = step; worstAxis = axis; worstAlpha = alpha; }
                }
                previous = out;
            }
            System.out.printf("[continuity] %s -> %s worst component step=%.6f (axis=%d, alpha=%.2f)%n",
                    java.util.Arrays.toString(start), java.util.Arrays.toString(end), worst, worstAxis, worstAlpha);
            assertTrue(worst < 0.05, "component discontinuity between adjacent alphas for "
                    + java.util.Arrays.toString(start) + " -> " + java.util.Arrays.toString(end)
                    + ": step=" + worst + " axis=" + worstAxis + " alpha=" + worstAlpha);
        }
    }

    @Test
    void singleAxisCrossFadeIsStillTheLinearMidpoint() {
        float[] out = blend(rotation(0.7, 0, 0), rotation(0.6, 0, 0), 0.5);
        assertEquals(0.65f, out[0], 1e-6f);
        assertEquals(0f, out[1], 1e-6f);
        assertEquals(0f, out[2], 1e-6f);
    }

    @Test
    void oppositeAnglesStillTakeTheShortArc() {
        float[] out = blend(rotation(3.0, 0, 0), rotation(-3.0, 0, 0), 0.5);
        assertEquals(PI, Math.abs(out[0]), 1e-5, "the short arc from +3 to -3 passes through +-PI");
        assertEquals(0f, out[1], 1e-5f);
        assertEquals(0f, out[2], 1e-5f);
        double worst = 0;
        for (int i = 1; i < 20; i++) worst = Math.max(worst, rotationError(rotation(3.0, 0, 0), rotation(-3.0, 0, 0), i * 0.05, blend(rotation(3.0, 0, 0), rotation(-3.0, 0, 0), i * 0.05)));
        assertTrue(worst < 1e-5, "short-arc fade must stay on the blended rotation, worst matrix error=" + worst);
    }

    @Test
    void theAlignedTripleIsTheSameRotationAsTheQuaternionBlend() {
        Random random = new Random(20261209L);
        double worst = 0;
        for (int k = 0; k < 2000; k++) {
            float[] start = rotation(random.nextDouble() * 6.2 - 3.1, random.nextDouble() * 3.0 - 1.5, random.nextDouble() * 6.2 - 3.1);
            float[] end = rotation(random.nextDouble() * 6.2 - 3.1, random.nextDouble() * 3.0 - 1.5, random.nextDouble() * 6.2 - 3.1);
            for (int i = 1; i < 20; i++) {
                double alpha = i * 0.05;
                worst = Math.max(worst, rotationError(start, end, alpha, blend(start, end, alpha)));
            }
        }
        System.out.printf("[rotation equivalence] worst matrix error over 2000 random pairs = %.3e%n", worst);
        assertTrue(worst < 1e-5, "branch alignment must not change the rotation; worst matrix error=" + worst);
    }

    @Test
    void gimbalPitchKeepsItsPoseAndItsRollSplit() {
        for (double pitch : new double[]{PI / 2, -PI / 2}) {
            float[] pose = rotation(0.4, pitch, 0.3);
            float[] midpoint = blend(pose, pose, 0.5);
            double error = rotationError(pose, pose, 0.5, midpoint);
            System.out.printf("[gimbal] pitch=%+.4f mid=%s matrix error=%.3e%n", pitch, java.util.Arrays.toString(midpoint), error);
            assertTrue(error < 1e-5, "at pitch +-PI/2 the roll/yaw split must be recovered from the start, not dropped; error=" + error);
            for (int axis = 0; axis < 3; axis++) assertEquals(pose[axis], midpoint[axis], 1e-4f);
        }
    }

    @Test
    void destinationMayAliasEitherInput() {
        float[] start = rotation(0.4, 2.2, -0.7);
        float[] end = rotation(-0.9, 2.6, 0.2);
        float[] expected = blend(start, end, 0.35);

        float[] aliasedStart = start.clone();
        PoseRotation.blend(aliasedStart, end, 0, 0.35, aliasedStart);
        assertArrayEquals(expected, aliasedStart, 0f, "writing over the start array must match");

        float[] aliasedEnd = end.clone();
        PoseRotation.blend(start, aliasedEnd, 0, 0.35, aliasedEnd);
        assertArrayEquals(expected, aliasedEnd, 0f, "writing over the end array must match");
    }
}
