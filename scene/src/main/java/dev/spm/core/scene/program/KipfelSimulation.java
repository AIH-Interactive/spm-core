package dev.spm.core.scene.program;

import java.util.function.Consumer;
import java.util.function.DoubleFunction;

/**
 * Compatibility program for the fingerprinted Kipfel attachment graph, in degrees and seconds.
 *
 * <p>Migrated verbatim from the host: the same excitation estimate, the same clamps
 * ({@link #MAX_EXCITATION}, {@link #MAX_OFFSET}, {@link #MAX_ANGULAR_SPEED}) and the same analytic
 * spring setup, so an existing model keeps its exact motion. It runs on the program clock
 * ({@link BoundedStepClock}) and on the shared filter operators of {@link AdaptivePhysicsGraph},
 * which is what makes a paused or teleporting program recovery instead of a spring injection.
 */
public final class KipfelSimulation {

    /** Excitation clamp in degrees per second. */
    public static final float MAX_EXCITATION = 60;

    /** Offset clamp in degrees. */
    public static final float MAX_OFFSET = 180;

    /** Angular speed clamp in degrees per second. */
    public static final float MAX_ANGULAR_SPEED = 720;

    /** Deterministic noise source; the host supplies its imported perlin sampler. */
    @FunctionalInterface
    public interface Noise {
        float sample(int seed, float x, float y);
    }

    public record Input(float groundSpeed, float verticalSpeed, float forward, float pitch, float yawSpeed, float bv) {
        boolean finite() {
            return Float.isFinite(this.groundSpeed) && Float.isFinite(this.verticalSpeed)
                    && Float.isFinite(this.forward) && Float.isFinite(this.pitch)
                    && Float.isFinite(this.yawSpeed) && Float.isFinite(this.bv);
        }
    }

    public record Output(long stepId, double time, boolean recovery, float target, float hair, float yaw, float pitch,
                         float deltaHair, float delta, float frontNoise, float tailResponse, float tailAngle) { }

    private final BoundedStepClock clock = new BoundedStepClock();
    private final Noise noise;
    private final int seed;
    private AdaptivePhysicsGraph.FirstOrder speed;
    private AdaptivePhysicsGraph.FirstOrder tailNoise;
    private AdaptivePhysicsGraph.SecondOrder hair;
    private AdaptivePhysicsGraph.SecondOrder yaw;
    private AdaptivePhysicsGraph.SecondOrder pitch;
    private AdaptivePhysicsGraph.SecondOrder delta;
    private Output output;
    private float lastHair;
    private double tailAngle;

    public KipfelSimulation(Noise noise) {
        this(noise, 14651);
    }

    public KipfelSimulation(Noise noise, int seed) {
        this.noise = noise;
        this.seed = seed;
    }

    public void advance(double time, DoubleFunction<Input> input) {
        advance(time, input, snapshot -> { });
    }

    public void advance(double time, DoubleFunction<Input> input, Consumer<Output> snapshots) {
        this.clock.advanceFrame(time, (id, stepTime, dt, recovery) -> {
            step(id, stepTime, dt, recovery, input.apply(stepTime));
            if (this.output != null && this.output.stepId() == id) {
                snapshots.accept(this.output);
            }
        });
    }

    public Output output() {
        return this.output;
    }

    public void recoverOnNextAdvance() {
        this.clock.recoverOnNextAdvance();
    }

    public float interpolation() {
        return this.clock.interpolation();
    }

    /** Blend the two directional targets continuously, including the {@code atan2(0,0)} singularity. */
    public static float targetAngle(Input input) {
        double ground = Math.max(0, input.groundSpeed());
        double vertical = input.verticalSpeed();
        double correction = vertical < 0 && vertical > -7.5
                ? Math.exp(-2 * ground) * (-3 * vertical * (vertical + 7.5)) : 0;
        double angle = 130 * Math.atan2(ground + correction, vertical + 3.5) / Math.PI;
        double forward = Math.max(-1, Math.min(1, input.forward()));
        return (float) (angle * forward);
    }

    private void step(long id, double time, double dt, boolean recovery, Input input) {
        if (input == null || !input.finite()) {
            return;
        }
        float ground = Math.max(0, input.groundSpeed());
        float front = this.noise.sample(this.seed, (float) (time * .3), 0)
                + this.noise.sample(this.seed + 1, (float) (time * .3), (float) (time * .3));
        float tail = Math.abs(this.noise.sample(this.seed + 2, (float) (time * .25), 0)
                + this.noise.sample(this.seed + 3, (float) (time * .25), (float) (time * .25)));
        if (!Float.isFinite(front) || !Float.isFinite(tail)) {
            return;
        }
        if (this.speed == null || recovery) {
            this.speed = new AdaptivePhysicsGraph.FirstOrder(ground, .1f, true);
            this.tailNoise = new AdaptivePhysicsGraph.FirstOrder(tail, 1, true);
        } else {
            this.speed.setArgs(ground, .1f, 0, 0);
            this.speed.update((float) dt);
            this.tailNoise.setArgs(tail, 1, 0, 0);
            this.tailNoise.update((float) dt);
        }
        float hairNoise = (float) (20 * this.noise.sample(this.seed + 4, (float) (5 * time), 0)
                * (1 - Math.exp(-.2 * Math.pow(this.speed.getValue(), 3))));
        if (!Float.isFinite(hairNoise)) {
            return;
        }
        float hairTarget = clamp(Math.max(-10, targetAngle(input) + hairNoise + clamp(input.bv(), 180))
                + clamp(input.pitch(), 90), MAX_OFFSET);
        float yawTarget = clamp(.03f * input.yawSpeed(), 60);
        float pitchTarget = clamp(input.pitch(), 90);
        float excitation;
        if (this.hair == null || recovery) {
            this.hair = new AdaptivePhysicsGraph.SecondOrder(hairTarget, .7f, .8f, 1, true);
            this.yaw = new AdaptivePhysicsGraph.SecondOrder(yawTarget, .8f, .4f, 1.2f, true);
            this.pitch = new AdaptivePhysicsGraph.SecondOrder(pitchTarget, .8f, .8f, 1, true);
            this.delta = new AdaptivePhysicsGraph.SecondOrder(0, 1, .8f, 1, true);
            this.lastHair = hairTarget;
            excitation = 0;
        } else {
            this.hair.setArgs(hairTarget, .7f, .8f, 1);
            this.hair.update((float) dt);
            this.yaw.setArgs(yawTarget, .8f, .4f, 1.2f);
            this.yaw.update((float) dt);
            this.pitch.setArgs(pitchTarget, .8f, .8f, 1);
            this.pitch.update((float) dt);
            float currentHair = limited(this.hair.getValue(), this.lastHair, MAX_OFFSET, dt);
            excitation = clamp((float) (-8 * (currentHair - this.lastHair) / (60 * dt)), MAX_EXCITATION);
            this.lastHair = currentHair;
            this.delta.setArgs(excitation, 1, .8f, 1);
            this.delta.update((float) dt);
        }
        float tailResponse = this.tailNoise.getValue() + .2f;
        this.tailAngle = (this.tailAngle + dt * tailResponse * 360) % 360;
        this.output = new Output(id, time, recovery, hairTarget, this.lastHair,
                limited(this.yaw.getValue(), this.output == null ? yawTarget : this.output.yaw(), 60, dt),
                limited(this.pitch.getValue(), this.output == null ? pitchTarget : this.output.pitch(), 90, dt),
                excitation, clamp(this.delta.getValue(), MAX_EXCITATION), front, tailResponse,
                (float) this.tailAngle);
    }

    private static float clamp(float value, float max) {
        return Math.max(-max, Math.min(max, value));
    }

    private static float limited(float value, float previous, float max, double dt) {
        float bounded = clamp(value, max);
        return dt == 0 ? bounded : previous + clamp(bounded - previous, (float) (MAX_ANGULAR_SPEED * dt));
    }
}
