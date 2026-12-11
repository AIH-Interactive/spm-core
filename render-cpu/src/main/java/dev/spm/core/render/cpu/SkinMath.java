package dev.spm.core.render.cpu;

/** Scalar matrix and quaternion helpers shared by the skinning paths. */
final class SkinMath {
    private SkinMath() {}

    /** Column-major 4x4 product. */
    static float[] multiply(float[] left, float[] right) {
        float[] result = new float[16];
        multiplyInto(left, 0, right, 0, result, 0);
        return result;
    }

    /** Zero-allocation column-major 4x4 product written directly into {@code out[outOff..outOff+15]}. */
    static void multiplyInto(float[] left, int leftOff, float[] right, int rightOff, float[] out, int outOff) {
        for (int column = 0; column < 4; column++) {
            int rCol = rightOff + column * 4;
            int oCol = outOff + column * 4;
            double r0 = right[rCol], r1 = right[rCol + 1], r2 = right[rCol + 2], r3 = right[rCol + 3];
            for (int row = 0; row < 4; row++) {
                double value = (double) left[leftOff + row] * r0
                        + (double) left[leftOff + 4 + row] * r1
                        + (double) left[leftOff + 8 + row] * r2
                        + (double) left[leftOff + 12 + row] * r3;
                out[oCol + row] = finite(value);
            }
        }
    }

    /** Inverse of a nonsingular affine column-major matrix, or null when the matrix is all zeros. */
    static float[] invertAffine(float[] m) {
        double a = m[0], b = m[4], c = m[8];
        double d = m[1], e = m[5], f = m[9];
        double g = m[2], h = m[6], i = m[10];
        double determinant = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
        if (determinant == 0) {
            for (float value : m) if (value != 0) throw new IllegalArgumentException("Singular bind matrix");
            return null;
        }
        if (!Double.isFinite(determinant)) throw new IllegalArgumentException("Unrepresentable bind matrix");
        double[] inverse = {e * i - f * h, c * h - b * i, b * f - c * e,
                f * g - d * i, a * i - c * g, c * d - a * f,
                d * h - e * g, b * g - a * h, a * e - b * d};
        float[] result = new float[16];
        // The cofactor list above is the adjugate in row-major order, so adj/det is the inverse in
        // row-major order; store it column-major to match BoneMatrices.
        for (int row = 0; row < 3; row++)
            for (int column = 0; column < 3; column++)
                result[column * 4 + row] = finite(inverse[row * 3 + column] / determinant);
        float tx = m[12], ty = m[13], tz = m[14];
        // The inverse translation is -R⁻¹·t, so this sum must run over the *translation* axis and index
        // R⁻¹ by that axis. Selecting t by `row` instead would compute -t[row]·(row sum of R⁻¹), which
        // coincidentally equals the correct answer on a pure-translation bind (all row sums are 1) and
        // silently disagrees as soon as the bind is rotated. SkinningMathTest pins the rotated case by
        // asserting the defining property M·M⁻¹ = I rather than a transcribed triple.
        for (int row = 0; row < 3; row++) {
            double value = 0;
            for (int axis = 0; axis < 3; axis++) {
                double component = axis == 0 ? tx : axis == 1 ? ty : tz;
                value -= (double) result[axis * 4 + row] * component;
            }
            result[12 + row] = finite(value);
        }
        result[3] = 0; result[7] = 0; result[11] = 0; result[15] = 1;
        return result;
    }

    /** Inverse transpose, or surviving area cofactors for a collapsed pose, in normal packing. */
    static float[] normalOf(float[] m) {
        float[] result = new float[9];
        normalOfInto(m, 0, result, 0);
        return result;
    }

    /** Zero-allocation inverse transpose written directly into {@code out[outOff..outOff+8]}. */
    static void normalOfInto(float[] m, int mOff, float[] out, int outOff) {
        double a = m[mOff], b = m[mOff + 4], c = m[mOff + 8];
        double d = m[mOff + 1], e = m[mOff + 5], f = m[mOff + 9];
        double g = m[mOff + 2], h = m[mOff + 6], i = m[mOff + 10];
        double determinant = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
        double divisor = determinant == 0 ? 1 : determinant;
        out[outOff]     = finite((e * i - f * h) / divisor);
        out[outOff + 1] = finite((c * h - b * i) / divisor);
        out[outOff + 2] = finite((b * f - c * e) / divisor);
        out[outOff + 3] = finite((f * g - d * i) / divisor);
        out[outOff + 4] = finite((a * i - c * g) / divisor);
        out[outOff + 5] = finite((c * d - a * f) / divisor);
        out[outOff + 6] = finite((d * h - e * g) / divisor);
        out[outOff + 7] = finite((b * g - a * h) / divisor);
        out[outOff + 8] = finite((a * e - b * d) / divisor);
    }

    /**
     * Rotation quaternion of a rigid column-major matrix with column scales removed.
     *
     * <p>A mirrored (negative-determinant) or singular matrix is not a rotation and is refused:
     * QDEF cannot represent a reflection, so silently extracting a "rotation" from one would publish
     * a wrong pose.</p>
     */
    static double[] quaternion(float[] m) {
        return quaternionAt(m, 0);
    }

    static double[] quaternionAt(float[] m, int mOff) {
        double c0x = m[mOff],     c0y = m[mOff + 1], c0z = m[mOff + 2];
        double c1x = m[mOff + 4], c1y = m[mOff + 5], c1z = m[mOff + 6];
        double c2x = m[mOff + 8], c2y = m[mOff + 9], c2z = m[mOff + 10];
        double l0 = Math.sqrt(c0x * c0x + c0y * c0y + c0z * c0z);
        double l1 = Math.sqrt(c1x * c1x + c1y * c1y + c1z * c1z);
        double l2 = Math.sqrt(c2x * c2x + c2y * c2y + c2z * c2z);
        if (l0 == 0 || l1 == 0 || l2 == 0) throw new IllegalArgumentException("Singular skin transform");
        double r00 = c0x / l0, r10 = c0y / l0, r20 = c0z / l0;
        double r01 = c1x / l1, r11 = c1y / l1, r21 = c1z / l1;
        double r02 = c2x / l2, r12 = c2y / l2, r22 = c2z / l2;
        double determinant = r00 * (r11 * r22 - r12 * r21) - r01 * (r10 * r22 - r12 * r20)
                + r02 * (r10 * r21 - r11 * r20);
        if (determinant < 0) throw new IllegalArgumentException("Mirrored skin transform");
        double trace = r00 + r11 + r22;
        double w, x, y, z;
        if (trace > 0) {
            double s = Math.sqrt(trace + 1) * 2;
            w = 0.25 * s; x = (r21 - r12) / s; y = (r02 - r20) / s; z = (r10 - r01) / s;
        } else if (r00 > r11 && r00 > r22) {
            double s = Math.sqrt(1 + r00 - r11 - r22) * 2;
            w = (r21 - r12) / s; x = 0.25 * s; y = (r01 + r10) / s; z = (r02 + r20) / s;
        } else if (r11 > r22) {
            double s = Math.sqrt(1 + r11 - r00 - r22) * 2;
            w = (r02 - r20) / s; x = (r01 + r10) / s; y = 0.25 * s; z = (r12 + r21) / s;
        } else {
            double s = Math.sqrt(1 + r22 - r00 - r11) * 2;
            w = (r10 - r01) / s; x = (r02 + r20) / s; y = (r12 + r21) / s; z = 0.25 * s;
        }
        double length = Math.sqrt(w * w + x * x + y * y + z * z);
        if (length == 0 || !Double.isFinite(length)) throw new IllegalArgumentException("Singular skin transform");
        return new double[] {w / length, x / length, y / length, z / length};
    }

    /** Hamilton product of two quaternions stored as (w,x,y,z). */
    static double[] multiplyQuaternion(double[] a, double[] b) {
        return new double[] {
                a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
                a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
                a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
                a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0]};
    }

    /** Rotates a vector by a unit quaternion stored as (w,x,y,z). */
    static double[] rotate(double[] q, double x, double y, double z) {
        double w = q[0], qx = q[1], qy = q[2], qz = q[3];
        double tx = 2 * (qy * z - qz * y), ty = 2 * (qz * x - qx * z), tz = 2 * (qx * y - qy * x);
        return new double[] {
                x + w * tx + (qy * tz - qz * ty),
                y + w * ty + (qz * tx - qx * tz),
                z + w * tz + (qx * ty - qy * tx)};
    }

    static float finite(double value) {
        float result = (float) value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("Unrepresentable skin result");
        return result;
    }
}
