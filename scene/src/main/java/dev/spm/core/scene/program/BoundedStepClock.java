package dev.spm.core.scene.program;

/**
 * Seconds-domain 60 Hz clock for adaptive Molang programs: rendering never decides how many
 * program steps run, a late draw cannot rewind an accepted observation, and a gap wider than the
 * eight-step window becomes one explicit recovery step instead of a replay storm.
 *
 * <p>Division of labour with {@code dev.spm.core.scene.FixedStepClock}: that class is the scene
 * loop's nanosecond rational clock (integer phase accumulation, per-advance catch-up window,
 * dropped whole steps reported to its caller). This class is the program clock the adaptive
 * animation engine carries, in the same seconds domain as {@code q.life_time}: it keeps an origin
 * and a whole-step index instead of a rational phase, so {@link #interpolation()} is a float in
 * {@code [0,1)} that a renderer can blend with, and a program that cannot service the gap
 * (<code>MAX_STEPS</code>) is recovered rather than silently resynchronised. Neither replaces the
 * other, and a scene may hold both at once.
 *
 * <p>All state is per instance; a program owns one clock and no clock is shared between programs.
 */
public final class BoundedStepClock {

    /** Nominal step of every program domain quantity; {@code q.life_time} advances by this much. */
    public static final double STEP = 1.0 / 60.0;

    /** Steps a single advance may service before the gap is treated as unservicable. */
    public static final int MAX_STEPS = 8;

    /** Tolerance that keeps {@code floor} from losing a boundary to binary rounding. */
    private static final double BOUNDARY_EPSILON = 1e-7;

    /**
     * Receives one completed step. {@code recovery} marks the single step that re-establishes the
     * origin after a discontinuity; such a step has {@code dt == 0} and no replayed history.
     */
    @FunctionalInterface
    public interface StepConsumer {
        void accept(long stepId, double time, double dt, boolean recovery);
    }

    private final double period;
    private boolean initialized;
    private double origin;
    private double observed;
    private long localStep;
    private long stepId;
    private boolean recoveryRequested;

    public BoundedStepClock() {
        this(STEP);
    }

    public BoundedStepClock(double period) {
        if (!Double.isFinite(period) || period <= 0) {
            throw new IllegalArgumentException("Step period must be finite and positive");
        }
        this.period = period;
    }

    public double period() {
        return this.period;
    }

    /** Requests one recovery step on the next advance; used for teleports, reloads and failures. */
    public void recoverOnNextAdvance() {
        this.recoveryRequested = true;
    }

    public boolean recoveryPending() {
        return this.recoveryRequested;
    }

    /**
     * Advance from a render pass. A pass that arrives earlier than the accepted observation is
     * ignored: only an explicit {@link #recoverOnNextAdvance()} may move the origin backwards.
     */
    public void advanceFrame(double time, StepConsumer consumer) {
        if (this.initialized && !this.recoveryRequested && time < this.observed) {
            return;
        }
        advance(time, consumer);
    }

    /** Advance from a value-domain observation; a rewind is a discontinuity, not an error. */
    public void advance(double time, StepConsumer consumer) {
        if (!Double.isFinite(time)) {
            return;
        }
        if (!this.initialized || this.recoveryRequested || time < this.observed) {
            this.recoveryRequested = false;
            recover(time, consumer);
            return;
        }
        long target = (long) Math.floor((time - this.origin) / this.period + BOUNDARY_EPSILON);
        if (target - this.localStep > MAX_STEPS) {
            recover(time, consumer);
            return;
        }
        this.observed = time;
        while (this.localStep < target) {
            this.localStep++;
            consumer.accept(++this.stepId, this.origin + this.localStep * this.period, this.period, false);
        }
    }

    private void recover(double time, StepConsumer consumer) {
        if (this.initialized) {
            this.stepId++;
        }
        this.initialized = true;
        this.origin = time;
        this.observed = time;
        this.localStep = 0;
        consumer.accept(this.stepId, time, 0, true);
    }

    /** Fraction of the current step already observed, clamped to {@code [0,1]}. */
    public float interpolation() {
        double fraction = (this.observed - this.origin) / this.period - this.localStep;
        return (float) Math.max(0, Math.min(1, fraction));
    }

    /** Identifier of the most recently executed step; program snapshots quote it. */
    public long stepId() {
        return this.stepId;
    }

    /** Accepted observation time in seconds; {@link Double#NEGATIVE_INFINITY} before the origin. */
    public double observed() {
        return this.initialized ? this.observed : Double.NEGATIVE_INFINITY;
    }
}
