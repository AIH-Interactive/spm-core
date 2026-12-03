package dev.spm.core.scene.program;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Health side channel plus finite-value fallback for one three-component pose sample.
 *
 * <p>The host engine evaluates a pose expression that may legally produce zero while having
 * failed, so a numeric result alone cannot prove the evaluation was healthy. {@link #sequence()}
 * is a per-thread monotonic failure counter: the runtime reads it around an evaluation and
 * discards the sample when it moved. The cache keeps the last accepted triple and hands back a
 * scratch array, so a rejected or partial sample can never alias the committed history a mixer is
 * still reading.
 *
 * <p>Replaces the host {@code EvaluationHealth} + {@code PoseValueCache} pair with a
 * {@code float[3]} value domain; no vector library is involved.
 */
public final class PoseScalarGuard {

    /** Thread-isolated failure counter; a worker thread never invalidates another's sample. */
    private static final ThreadLocal<long[]> FAILURES = ThreadLocal.withInitial(() -> new long[1]);

    private final float[] last = new float[3];
    private final float[] scratch = new float[3];
    private boolean rejected;

    public PoseScalarGuard(float x, float y, float z) {
        this.last[0] = x;
        this.last[1] = y;
        this.last[2] = z;
    }

    /** Current health of the calling thread's evaluation stack. */
    public static long sequence() {
        return FAILURES.get()[0];
    }

    /** Records that an evaluation failed in a way its numeric result cannot express. */
    public static void invalid() {
        FAILURES.get()[0]++;
    }

    /**
     * Samples one expression. The result is the internal scratch array holding either the accepted
     * triple or, when the sample was rejected, the previous accepted triple. {@link #rejected()}
     * reports which. A supplier that throws marks the thread unhealthy.
     */
    public float[] sample(Supplier<float[]> expression) {
        Objects.requireNonNull(expression);
        long before = sequence();
        this.rejected = true;
        try {
            float[] next = expression.get();
            if (next != null && next.length >= 3
                    && Float.isFinite(next[0]) && Float.isFinite(next[1]) && Float.isFinite(next[2])
                    && before == sequence()) {
                this.last[0] = next[0];
                this.last[1] = next[1];
                this.last[2] = next[2];
                this.rejected = false;
            }
        } catch (RuntimeException failure) {
            invalid();
        }
        this.scratch[0] = this.last[0];
        this.scratch[1] = this.last[1];
        this.scratch[2] = this.last[2];
        return this.scratch;
    }

    /** True when the last sample was rejected and the committed triple was retained. */
    public boolean rejected() {
        return this.rejected;
    }

    /** Snapshot of the committed triple; never the scratch array. */
    public float[] committed() {
        return new float[] {this.last[0], this.last[1], this.last[2]};
    }

    public float x() {
        return this.last[0];
    }

    public float y() {
        return this.last[1];
    }

    public float z() {
        return this.last[2];
    }
}
