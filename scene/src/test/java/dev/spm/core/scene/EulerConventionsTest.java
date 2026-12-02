package dev.spm.core.scene;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link EulerConventions} matches host {@code CoreEulerCompat} bit-for-bit across
 * cardinal, compound, and gimbal-lock angles, and preserves 3x3 rotation matrices.
 */
class EulerConventionsTest {

    private static final float[][] TEST_ANGLES_DEG = {
            {0.0f, 0.0f, 0.0f},
            {90.0f, 0.0f, 0.0f},
            {0.0f, 90.0f, 0.0f},
            {0.0f, 0.0f, 90.0f},
            {-90.0f, 0.0f, 0.0f},
            {0.0f, -90.0f, 0.0f},
            {0.0f, 0.0f, -90.0f},
            {180.0f, 0.0f, 0.0f},
            {-140.0f, 0.0f, 25.0f},
            {30.0f, 45.0f, 60.0f},
            {-35.5f, 72.25f, -118.75f},
            {12.5f, -37.25f, 88.75f},
            {-65.0f, 110.0f, -40.0f},
            {25.0f, 90.0f, 40.0f},   // gimbal lock +90
            {-15.0f, -90.0f, 30.0f}  // gimbal lock -90
    };

    /** Reference implementation identical to host CoreEulerCompat.xyzToHostStorage. */
    private static float[] hostReferenceDegrees(float xDeg, float yDeg, float zDeg) {
        double[] authoredRadians = AnimationSampler.fromConvention(
                new double[]{xDeg, yDeg, zDeg}, AnimationSampler.AxisConvention.POSITIVE_DEGREES);
        double[] zyx = AnimationSampler.reorder(
                authoredRadians, AnimationSampler.EulerOrder.ZYX, AnimationSampler.EulerOrder.XYZ);
        return new float[]{
                (float) -Math.toDegrees(zyx[0]),
                (float) -Math.toDegrees(zyx[1]),
                (float) Math.toDegrees(zyx[2])};
    }

    /** Reference implementation identical to host CoreEulerCompat.xyzRadiansToHostStorageRadians. */
    private static double[] hostReferenceRadians(double xRad, double yRad, double zRad) {
        float[] degrees = hostReferenceDegrees(
                (float) Math.toDegrees(xRad),
                (float) Math.toDegrees(yRad),
                (float) Math.toDegrees(zRad));
        return new double[]{
                Math.toRadians(degrees[0]),
                Math.toRadians(degrees[1]),
                Math.toRadians(degrees[2])};
    }

    @Test
    void toHostStorageDegreesMatchesCoreEulerCompatBitForBit() {
        for (float[] angle : TEST_ANGLES_DEG) {
            float[] expected = hostReferenceDegrees(angle[0], angle[1], angle[2]);
            float[] actual = EulerConventions.toHostStorageDegrees(angle[0], angle[1], angle[2]);
            assertEquals(Float.floatToRawIntBits(expected[0]), Float.floatToRawIntBits(actual[0]),
                    "X bit mismatch for " + formatAngle(angle));
            assertEquals(Float.floatToRawIntBits(expected[1]), Float.floatToRawIntBits(actual[1]),
                    "Y bit mismatch for " + formatAngle(angle));
            assertEquals(Float.floatToRawIntBits(expected[2]), Float.floatToRawIntBits(actual[2]),
                    "Z bit mismatch for " + formatAngle(angle));
        }
    }

    @Test
    void toHostStorageRadiansMatchesCoreEulerCompatBitForBit() {
        for (float[] angle : TEST_ANGLES_DEG) {
            double xRad = Math.toRadians(angle[0]);
            double yRad = Math.toRadians(angle[1]);
            double zRad = Math.toRadians(angle[2]);
            double[] expected = hostReferenceRadians(xRad, yRad, zRad);
            double[] actual = EulerConventions.toHostStorageRadians(xRad, yRad, zRad);
            assertEquals(Double.doubleToRawLongBits(expected[0]), Double.doubleToRawLongBits(actual[0]),
                    "X rad bit mismatch for " + formatAngle(angle));
            assertEquals(Double.doubleToRawLongBits(expected[1]), Double.doubleToRawLongBits(actual[1]),
                    "Y rad bit mismatch for " + formatAngle(angle));
            assertEquals(Double.doubleToRawLongBits(expected[2]), Double.doubleToRawLongBits(actual[2]),
                    "Z rad bit mismatch for " + formatAngle(angle));
        }
    }

    @Test
    void hostStoragePreservesRotationMatrixAndRoundTrips() {
        for (float[] angle : TEST_ANGLES_DEG) {
            double[] authoredRad = AnimationSampler.fromConvention(
                    new double[]{angle[0], angle[1], angle[2]},
                    AnimationSampler.AxisConvention.POSITIVE_DEGREES);
            double[] expectedMatrix = AnimationSampler.toMatrix(authoredRad, AnimationSampler.EulerOrder.ZYX);

            // Convert POSITIVE_DEGREES -> HOST_STORAGE -> CORE_RADIANS -> matrix
            double[] hostStorage = EulerConventions.convert(
                    new double[]{angle[0], angle[1], angle[2]},
                    EulerConventions.Convention.POSITIVE_DEGREES,
                    EulerConventions.Convention.HOST_STORAGE);
            double[] hostRadInXyz = AnimationSampler.fromConvention(
                    hostStorage, EulerConventions.Convention.HOST_STORAGE.axisConvention());
            double[] actualMatrix = AnimationSampler.toMatrix(hostRadInXyz, AnimationSampler.EulerOrder.XYZ);
            assertArrayEquals(expectedMatrix, actualMatrix, 1e-9,
                    "Matrix mismatch for " + formatAngle(angle));

            // Round-trip HOST_STORAGE -> POSITIVE_DEGREES preserves matrix
            double[] roundTripped = EulerConventions.convert(
                    hostStorage,
                    EulerConventions.Convention.HOST_STORAGE,
                    EulerConventions.Convention.POSITIVE_DEGREES);
            double[] roundTrippedRad = AnimationSampler.fromConvention(
                    roundTripped, AnimationSampler.AxisConvention.POSITIVE_DEGREES);
            double[] roundTrippedMatrix = AnimationSampler.toMatrix(roundTrippedRad, AnimationSampler.EulerOrder.ZYX);
            assertArrayEquals(expectedMatrix, roundTrippedMatrix, 1e-9,
                    "Round-trip matrix mismatch for " + formatAngle(angle));
        }
    }

    @Test
    void isNumericTripletDetectsMolangAndShortArrays() {
        assertTrue(EulerConventions.isNumericTriplet(new Object[]{1.0, 2.0f, 3}));
        assertFalse(EulerConventions.isNumericTriplet(null));
        assertFalse(EulerConventions.isNumericTriplet(new Object[]{1.0, 2.0}));
        assertFalse(EulerConventions.isNumericTriplet(new Object[]{"query.anim_time", 0.0, 25.0}));
        assertFalse(EulerConventions.isNumericTriplet(new Object[]{0.0, null, 25.0}));
    }

    private static String formatAngle(float[] a) {
        return "(" + a[0] + ", " + a[1] + ", " + a[2] + ")";
    }
}
