package dev.spm.core.scene;

import java.util.Objects;

/**
 * Named Euler angle conventions and host-storage conversions built strictly on
 * {@link AnimationSampler#fromConvention(double[], AnimationSampler.AxisConvention)} and
 * {@link AnimationSampler#reorder(double[], AnimationSampler.EulerOrder, AnimationSampler.EulerOrder)}.
 *
 * <p>Replaces duplicated host Euler conversion math while keeping {@link AnimationSampler}
 * unchanged and preserving bit-exact equivalence with {@code CoreEulerCompat}.</p>
 */
public final class EulerConventions {

    private EulerConventions() {
    }

    /**
     * Named Euler authoring / storage conventions combining axis sign/units with composition order.
     */
    public enum Convention {
        /**
         * Positive-axis degrees (Blockbench / glTF authoring) composed in Core's {@code Rx*Ry*Rz} ({@code ZYX}) order.
         */
        POSITIVE_DEGREES(AnimationSampler.AxisConvention.POSITIVE_DEGREES, AnimationSampler.EulerOrder.ZYX),
        /**
         * YSM bone-space degrees ({@code -x, -y, +z}) composed in Core's {@code Rx*Ry*Rz} ({@code ZYX}) order.
         */
        YSM_DEGREES(AnimationSampler.AxisConvention.YSM_DEGREES, AnimationSampler.EulerOrder.ZYX),
        /**
         * Core literal radians composed in {@code Rx*Ry*Rz} ({@code ZYX}) order.
         */
        CORE_RADIANS(AnimationSampler.AxisConvention.LITERAL, AnimationSampler.EulerOrder.ZYX),
        /**
         * Host renderer storage degrees: {@code (-x, -y, +z)} decomposed for {@code Rz*Ry*Rx} ({@code XYZ}) composition.
         */
        HOST_STORAGE(AnimationSampler.AxisConvention.YSM_DEGREES, AnimationSampler.EulerOrder.XYZ);

        private final AnimationSampler.AxisConvention axisConvention;
        private final AnimationSampler.EulerOrder eulerOrder;

        Convention(AnimationSampler.AxisConvention axisConvention, AnimationSampler.EulerOrder eulerOrder) {
            this.axisConvention = axisConvention;
            this.eulerOrder = eulerOrder;
        }

        /** Axis sign and unit convention used by this Euler representation. */
        public AnimationSampler.AxisConvention axisConvention() {
            return axisConvention;
        }

        /** Rotation composition order used by this Euler representation. */
        public AnimationSampler.EulerOrder eulerOrder() {
            return eulerOrder;
        }
    }

    /**
     * Converts positive-axis degrees ({@link Convention#POSITIVE_DEGREES}) into host storage degrees
     * ({@link Convention#HOST_STORAGE}), matching {@code CoreEulerCompat.xyzToHostStorage} bit-for-bit.
     *
     * @param xDeg X rotation in degrees
     * @param yDeg Y rotation in degrees
     * @param zDeg Z rotation in degrees
     * @return 3-element float array {@code [-deg(zyxX), -deg(zyxY), +deg(zyxZ)]}
     */
    public static float[] toHostStorageDegrees(float xDeg, float yDeg, float zDeg) {
        double[] authoredRadians = AnimationSampler.fromConvention(
                new double[]{xDeg, yDeg, zDeg},
                AnimationSampler.AxisConvention.POSITIVE_DEGREES);
        double[] zyx = AnimationSampler.reorder(
                authoredRadians,
                AnimationSampler.EulerOrder.ZYX,
                AnimationSampler.EulerOrder.XYZ);
        return new float[]{
                (float) -Math.toDegrees(zyx[0]),
                (float) -Math.toDegrees(zyx[1]),
                (float) Math.toDegrees(zyx[2])
        };
    }

    /**
     * Converts positive-axis radians into host storage radians, matching
     * {@code CoreEulerCompat.xyzRadiansToHostStorageRadians} bit-for-bit.
     *
     * @param xRad X rotation in radians
     * @param yRad Y rotation in radians
     * @param zRad Z rotation in radians
     * @return 3-element double array in host storage radians
     */
    public static double[] toHostStorageRadians(double xRad, double yRad, double zRad) {
        float[] degrees = toHostStorageDegrees(
                (float) Math.toDegrees(xRad),
                (float) Math.toDegrees(yRad),
                (float) Math.toDegrees(zRad));
        return new double[]{
                Math.toRadians(degrees[0]),
                Math.toRadians(degrees[1]),
                Math.toRadians(degrees[2])
        };
    }

    /**
     * Converts an Euler triple from one named {@link Convention} to another while preserving the
     * represented 3D rotation.
     *
     * @param euler 3-element Euler triple in {@code from} units and order
     * @param from  source convention
     * @param to    target convention
     * @return fresh 3-element double array in {@code to} units and order
     */
    public static double[] convert(double[] euler, Convention from, Convention to) {
        Objects.requireNonNull(euler, "euler");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (euler.length < 3) {
            throw new IllegalArgumentException("Three angles are required");
        }
        double[] radiansInFromOrder = AnimationSampler.fromConvention(euler, from.axisConvention());
        double[] radiansInToOrder = AnimationSampler.reorder(radiansInFromOrder, from.eulerOrder(), to.eulerOrder());
        boolean degrees = to.axisConvention() != AnimationSampler.AxisConvention.LITERAL;
        boolean negateXY = to.axisConvention() == AnimationSampler.AxisConvention.YSM_DEGREES;
        double[] out = new double[3];
        for (int axis = 0; axis < 3; axis++) {
            double value = degrees ? Math.toDegrees(radiansInToOrder[axis]) : radiansInToOrder[axis];
            out[axis] = (negateXY && axis < 2) ? -value : value;
        }
        return out;
    }

    /**
     * Returns {@code true} if {@code values} contains at least 3 elements and all 3 are {@link Number}s
     * (false when null, short, or containing Molang string expressions).
     *
     * @param values candidate triplet
     * @return {@code true} if statically numeric
     */
    public static boolean isNumericTriplet(Object[] values) {
        if (values == null || values.length < 3) {
            return false;
        }
        return values[0] instanceof Number && values[1] instanceof Number && values[2] instanceof Number;
    }
}
