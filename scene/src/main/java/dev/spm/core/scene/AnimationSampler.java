package dev.spm.core.scene;

import java.util.Objects;

/**
 * One implementation of the curve arithmetic every animation source in this runtime shares.
 *
 * <p>Four libraries used to carry their own copy of "find the segment, then step, lerp or spline":
 * {@link PoseAnimationLibrary}, the Blockbench clip evaluator, the Figura clip evaluator and
 * {@link GltfAnimationLibrary}. They agreed on the arithmetic and disagreed only where the formats
 * genuinely differ, so the differences are named here rather than duplicated:
 * <ul>
 *   <li>{@link Interpolation} — linear, step or spline. A step key returns its own value; a spline
 *       segment also needs its neighbours;</li>
 *   <li>{@link SamplingProfile} — the tangent rule. {@code CARDINAL} is the uniform cardinal spline
 *       Blockbench and Figura author with; {@code HISTORICAL_YSM} is the d253 uniform-tangent form
 *       the historical YSM payloads were authored against; {@code NON_UNIFORM} is Barry-Goldman,
 *       which keeps unevenly spaced Bedrock keys from overshooting. These are different authored
 *       semantics, so they are <em>not</em> merged into one curve;</li>
 *   <li>{@link AxisConvention} — how a sampled component becomes a Core value. Rotation axes are
 *       signed differently per source ({@code +deg} for Blockbench, {@code -x,-y,+z} for YSM bone
 *       space), and that difference is semantic: it is exposed here and applied only by the caller
 *       that owns the convention, never assumed by the curve.</li>
 * </ul>
 *
 * <p>Budget accounting deliberately stays with the caller. Each library charges its own shape — per
 * track, per bone, or per binary-search step — and moving that here would change what a caller pays
 * for work it did not ask for. {@link #interpolate} is pure arithmetic over already-resolved keys
 * and never touches a {@link ScriptBudget}.
 */
public final class AnimationSampler {
    private AnimationSampler() {}

    /** Curve shape of one authored key. */
    public enum Interpolation { LINEAR, STEP, CATMULL_ROM }
    /** Tangent rule of one spline segment; the value is the authored profile, not a preference. */
    public enum SamplingProfile { CARDINAL, HISTORICAL_YSM, NON_UNIFORM }
    /** How an authored component becomes a Core value. */
    public enum AxisConvention {
        /** The value is already a Core unit (a position, a scale, or a pre-converted angle). */
        LITERAL,
        /** Degrees on the positive axes, as Blockbench and glTF author rotations. */
        POSITIVE_DEGREES,
        /** Degrees in YSM bone space, where the x and y axes are negated. */
        YSM_DEGREES
    }

    /**
     * The order an euler triple is composed in.
     *
     * <p>This is a different question from {@link AxisConvention}: the convention says which units and
     * signs an author writes, the order says how the three angles combine into one rotation. Both
     * exist because two files can agree on degrees and still disagree on order, and converting between
     * them is not a sign change.
     */
    public enum EulerOrder {
        /** Core's own order: {@code R = Rx(x) * Ry(y) * Rz(z)} — z applied first, x last. */
        ZYX,
        /** The common authoring overlay {@code R = Rz(z) * Ry(y) * Rx(x)} — x applied first, z last. */
        XYZ
    }

    /** Random-access view of one component's keys; the owner keeps its own storage. */
    public interface Track {
        int keyCount();
        double keyTime(int key);
        Interpolation interpolation(int key);
        /** Value of one axis at one key, already evaluated for any expression the caller owns. */
        double component(int key, int axis);
    }

    /**
     * Index of the last key at or before {@code time}, clamped into {@code [0, count-1]}.
     *
     * <p>Binary search, matching what the historical implementations did: identical to a linear scan
     * on sorted keys, and a duplicate time resolves to the last key of the run.
     */
    public static int leftKey(double[] times, int count, double time) {
        Objects.requireNonNull(times);
        if (count <= 0) throw new IllegalArgumentException("No keys to sample");
        int low = 0, high = count;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (times[middle] <= time) low = middle + 1; else high = middle;
        }
        return Math.max(0, Math.min(count - 1, low - 1));
    }

    /** Same search over a {@link Track}'s own storage. */
    public static int leftKey(Track track, double time) {
        Objects.requireNonNull(track);
        int count = track.keyCount();
        if (count <= 0) throw new IllegalArgumentException("No keys to sample");
        int low = 0, high = count;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (track.keyTime(middle) <= time) low = middle + 1; else high = middle;
        }
        return Math.max(0, Math.min(count - 1, low - 1));
    }

    /**
     * Samples one three-component track at {@code time}.
     *
     * <p>Convenience for callers whose keys are plain values: it asks {@link Track} for every key the
     * segment needs. A caller whose keys are expressions, and whose budget must be charged per
     * evaluation, resolves its own keys and calls {@link #interpolate} instead.
     */
    public static double[] sample(Track track, double time, SamplingProfile profile) {
        Objects.requireNonNull(track);
        Objects.requireNonNull(profile);
        int count = track.keyCount();
        if (count == 0) throw new IllegalArgumentException("No keys to sample");
        if (count == 1 || time <= track.keyTime(0)) return values(track, 0);
        if (time >= track.keyTime(count - 1)) return values(track, count - 1);
        int left = leftKey(track, time);
        int right = Math.min(count - 1, left + 1);
        if (left == right) return values(track, left);
        Interpolation leftMode = track.interpolation(left);
        if (leftMode == Interpolation.STEP) return values(track, left);
        Interpolation mode = leftMode == Interpolation.CATMULL_ROM
                || track.interpolation(right) == Interpolation.CATMULL_ROM
                ? Interpolation.CATMULL_ROM : Interpolation.LINEAR;
        int before = Math.max(0, left - 1), after = Math.min(count - 1, right + 1);
        double t1 = track.keyTime(left), t2 = track.keyTime(right);
        double u = (time - t1) / (t2 - t1);
        double[] result = new double[3];
        interpolate(mode, profile, u, time, track.keyTime(before), t1, t2, track.keyTime(after),
                values(track, before), values(track, left), values(track, right), values(track, after), result);
        return result;
    }

    /**
     * Interpolates one segment from already-evaluated values.
     *
     * @param mode    segment shape; {@code STEP} returns {@code left} unchanged
     * @param profile tangent rule, ignored by {@code LINEAR} and {@code STEP}
     * @param u       normalized position inside the segment, in {@code [0,1]}
     * @param time    absolute sample time; only the non-uniform profile reads it, and it reads the
     *                absolute value rather than {@code u} so that profile stays bit-identical to the
     *                historical implementation
     * @param t0      time of {@code before}; only the non-uniform profile reads it
     * @param t1      time of {@code left}
     * @param t2      time of {@code right}
     * @param t3      time of {@code after}; only the non-uniform profile reads it
     * @param before  value before the segment; the caller clamps it to {@code left} at the first key
     * @param left    value at the segment start
     * @param right   value at the segment end
     * @param after   value after the segment; the caller clamps it to {@code right} at the last key
     * @param out     receives three components, in the same order as the inputs
     */
    public static void interpolate(Interpolation mode, SamplingProfile profile, double u, double time,
                                   double t0, double t1, double t2, double t3,
                                   double[] before, double[] left, double[] right, double[] after,
                                   double[] out) {
        Objects.requireNonNull(mode);
        Objects.requireNonNull(profile);
        Objects.requireNonNull(before);
        Objects.requireNonNull(left);
        Objects.requireNonNull(right);
        Objects.requireNonNull(after);
        Objects.requireNonNull(out);
        if (out.length < 3 || left.length < 3 || right.length < 3 || before.length < 3 || after.length < 3) {
            throw new IllegalArgumentException("Interpolation needs three components per value");
        }
        if (mode == Interpolation.STEP) {
            out[0] = left[0]; out[1] = left[1]; out[2] = left[2];
            return;
        }
        if (mode == Interpolation.LINEAR) {
            for (int axis = 0; axis < 3; axis++) out[axis] = left[axis] + (right[axis] - left[axis]) * u;
            return;
        }
        switch (profile) {
            case CARDINAL -> {
                // Uniform cardinal spline: the Blockbench and Figura authored curve.
                double u2 = u * u, u3 = u2 * u;
                for (int axis = 0; axis < 3; axis++) {
                    out[axis] = 0.5 * ((2.0 * left[axis]) + (-before[axis] + right[axis]) * u
                            + (2.0 * before[axis] - 5.0 * left[axis] + 4.0 * right[axis] - after[axis]) * u2
                            + (-before[axis] + 3.0 * left[axis] - 3.0 * right[axis] + after[axis]) * u3);
                }
            }
            case HISTORICAL_YSM -> {
                // d253 EasingType.buildCatmullRomKeyFrame / MathUtil.catmullRom: the segment's u is
                // normalized locally and the neighbouring tangents are uniform.
                double u2 = u * u, u3 = u2 * u;
                for (int axis = 0; axis < 3; axis++) {
                    double m0 = (right[axis] - before[axis]) / 2;
                    double m1 = (after[axis] - left[axis]) / 2;
                    out[axis] = (2 * left[axis] - 2 * right[axis] + m0 + m1) * u3
                            + (-3 * left[axis] + 3 * right[axis] - 2 * m0 - m1) * u2
                            + m0 * u + left[axis];
                }
            }
            case NON_UNIFORM -> {
                // Non-uniform Catmull-Rom (Barry-Goldman): tangents are scaled by the real key
                // intervals, so unevenly spaced keys do not overshoot.
                double h12 = t2 - t1;
                for (int axis = 0; axis < 3; axis++) {
                    double a1 = ((t1 - time) * before[axis] + (time - t0) * left[axis]) / (t1 - t0);
                    double a2 = ((t2 - time) * left[axis] + (time - t1) * right[axis]) / h12;
                    double a3 = ((t3 - time) * right[axis] + (time - t2) * after[axis]) / (t3 - t2);
                    double b1 = ((t2 - time) * a1 + (time - t0) * a2) / (t2 - t0);
                    double b2 = ((t3 - time) * a2 + (time - t1) * a3) / (t3 - t1);
                    out[axis] = ((t2 - time) * b1 + (time - t1) * b2) / h12;
                }
            }
        }
    }

    /**
     * Applies one authored axis convention to a sampled component.
     *
     * <p>Rotations are the only channel where this matters, and the caller states which convention
     * its source authored rather than letting the curve guess.
     */
    public static double convert(double value, AxisConvention convention, int axis) {
        Objects.requireNonNull(convention);
        if (axis < 0 || axis > 2) throw new IllegalArgumentException("Axis must be 0..2");
        return switch (convention) {
            case LITERAL -> value;
            case POSITIVE_DEGREES -> Math.toRadians(value);
            case YSM_DEGREES -> axis < 2 ? -Math.toRadians(value) : Math.toRadians(value);
        };
    }

    // ---------------------------------------------------------------------------------------------
    // Inverse direction: from Core's final rotation matrix back to an author's units.
    //
    // A Host that must write a pose back into its own authoring format needs the opposite of
    // `convert`: decompose the Core rotation into the source's euler triple. Core composes
    // R = Rx(x) * Ry(y) * Rz(z) (the same order `BoneEvaluator` builds), so the decomposition is
    // fixed here rather than guessed per caller.
    // ---------------------------------------------------------------------------------------------

    /** A convention's per-axis sign when reading or writing authored rotation values. */
    private static double sign(AxisConvention convention, int axis) {
        return convention == AxisConvention.YSM_DEGREES && axis < 2 ? -1.0 : 1.0;
    }
    /** True when the convention stores angles in degrees rather than radians. */
    private static boolean degrees(AxisConvention convention) {
        return convention != AxisConvention.LITERAL;
    }

    /**
     * Composes a Core rotation into a row-major 3x3 matrix, in Core's {@code Rx*Ry*Rz} order.
     *
     * @param eulerRadians three Core radians, x then y then z
     * @return nine doubles, row-major
     */
    public static double[] toMatrix(double[] eulerRadians) {
        Objects.requireNonNull(eulerRadians);
        if (eulerRadians.length < 3) throw new IllegalArgumentException("Three angles are required");
        double cx = Math.cos(eulerRadians[0]), sx = Math.sin(eulerRadians[0]);
        double cy = Math.cos(eulerRadians[1]), sy = Math.sin(eulerRadians[1]);
        double cz = Math.cos(eulerRadians[2]), sz = Math.sin(eulerRadians[2]);
        return new double[] {
                cy * cz, -cy * sz, sy,
                cx * sz + sx * sy * cz, cx * cz - sx * sy * sz, -sx * cy,
                sx * sz - cx * sy * cz, sx * cz + cx * sy * sz, cx * cy
        };
    }

    /**
     * Decomposes a row-major 3x3 rotation matrix into Core radians.
     *
     * <p>Gimbal lock ({@code |m02| >= 1}) is not an error and not an ambiguity the caller has to
     * resolve: {@code x} is pinned to zero and the whole rotation is carried by {@code z}, which
     * reproduces the same matrix. Two decompositions of a locked rotation therefore always agree.
     */
    public static double[] fromMatrix(double[] matrix) {
        Objects.requireNonNull(matrix);
        if (matrix.length < 9) throw new IllegalArgumentException("A 3x3 matrix is required");
        double m02 = Math.max(-1.0, Math.min(1.0, matrix[2]));
        double y = Math.asin(m02);
        double cosY = Math.cos(y);
        double x, z;
        if (Math.abs(cosY) > 1e-9) {
            x = Math.atan2(-matrix[5], matrix[8]);
            z = Math.atan2(-matrix[1], matrix[0]);
        } else {
            // Locked: the x/z rotation axis pair collapses onto one axis. x is pinned to zero so the
            // result is deterministic; the matrix still round-trips because z carries the rotation.
            x = 0.0;
            z = Math.atan2(matrix[3], matrix[4]);
        }
        return new double[] {x, y, z};
    }

    /**
     * Converts a Core rotation matrix into another convention's authored euler triple.
     *
     * <p>This is the inverse of {@link #convert} in the sense the Host needs: decompose in Core's
     * order, then express each component in the target's units and signs. It is a pure function of the
     * matrix, so a pose can be written back without asking the caller to remember how it was read.
     */
    public static double[] toConvention(double[] coreMatrix, AxisConvention target) {
        Objects.requireNonNull(target);
        double[] core = fromMatrix(coreMatrix);
        double[] out = new double[3];
        for (int axis = 0; axis < 3; axis++) {
            double value = degrees(target) ? Math.toDegrees(core[axis]) : core[axis];
            out[axis] = value * sign(target, axis);
        }
        return out;
    }

    /** Composes the inverse direction: an authored euler triple back into Core radians. */
    public static double[] fromConvention(double[] authoredEuler, AxisConvention source) {
        Objects.requireNonNull(authoredEuler);
        Objects.requireNonNull(source);
        if (authoredEuler.length < 3) throw new IllegalArgumentException("Three angles are required");
        double[] out = new double[3];
        for (int axis = 0; axis < 3; axis++) {
            double value = authoredEuler[axis] * sign(source, axis);
            out[axis] = degrees(source) ? Math.toRadians(value) : value;
        }
        return out;
    }

    /**
     * Expresses one rotation in another axis convention without touching its order.
     *
     * <p>Rarely enough the whole story is units: a host that authors degrees may need Core radians, or
     * the other way round, while both sides compose in the same order. For a change of order use
     * {@link #reorder}.
     */
    public static double[] toConvention(double[] authoredEuler, AxisConvention from, AxisConvention to) {
        Objects.requireNonNull(from);
        Objects.requireNonNull(to);
        return toConvention(toMatrix(fromConvention(authoredEuler, from)), to);
    }

    /**
     * Re-expresses one rotation in another euler order.
     *
     * <p>The value of this primitive is that the rotation is preserved exactly and only its
     * representation changes: compose in {@code from}, decompose in {@code to}. An author triple
     * written XYZ therefore becomes the ZYX triple that produces the same pose, which is what a host
     * otherwise builds by composing, transposing and re-decomposing by hand. Gimbal lock uses
     * {@link #fromMatrix}'s rule (x pinned to zero), so the result is deterministic.
     */
    public static double[] reorder(double[] authoredEuler, EulerOrder from, EulerOrder to) {
        Objects.requireNonNull(authoredEuler);
        Objects.requireNonNull(from);
        Objects.requireNonNull(to);
        if (authoredEuler.length < 3) throw new IllegalArgumentException("Three angles are required");
        if (from == to) return new double[] {authoredEuler[0], authoredEuler[1], authoredEuler[2]};
        return fromMatrix(toMatrix(authoredEuler, from), to);
    }

    /**
     * Composes a triple in an explicit order into a row-major 3x3 matrix.
     *
     * <p>{@code XYZ} is the transpose of {@code ZYX} with negated angles, which is exactly why the
     * transpose trick a host uses by hand works; expressing it here keeps that identity in one place.
     */
    public static double[] toMatrix(double[] eulerRadians, EulerOrder order) {
        Objects.requireNonNull(order);
        if (order == EulerOrder.ZYX) return toMatrix(eulerRadians);
        double[] negated = {-eulerRadians[0], -eulerRadians[1], -eulerRadians[2]};
        return transpose(toMatrix(negated));
    }

    /** Decomposes a matrix in an explicit order, with the same gimbal rule as {@link #fromMatrix}. */
    public static double[] fromMatrix(double[] matrix, EulerOrder order) {
        Objects.requireNonNull(order);
        if (order == EulerOrder.ZYX) return fromMatrix(matrix);
        double[] reversed = fromMatrix(transpose(matrix));
        return new double[] {-reversed[0], -reversed[1], -reversed[2]};
    }

    /** Row-major 3x3 transpose; the identity that makes {@link #toMatrix(double[], EulerOrder)} exact. */
    public static double[] transpose(double[] matrix) {
        Objects.requireNonNull(matrix);
        if (matrix.length < 9) throw new IllegalArgumentException("A 3x3 matrix is required");
        return new double[] {
                matrix[0], matrix[3], matrix[6],
                matrix[1], matrix[4], matrix[7],
                matrix[2], matrix[5], matrix[8]
        };
    }

    private static double[] values(Track track, int key) {
        return new double[] {track.component(key, 0), track.component(key, 1), track.component(key, 2)};
    }
}


