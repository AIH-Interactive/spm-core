package dev.spm.core.api.action.runtime;

/**
 * Frame-level snapshot of the actor's base locomotion state.
 *
 * <p>Collected once per frame by the Host from the live entity, then mapped to the single
 * authoritative {@link LocomotionState} through {@link LocomotionStateResolver#resolveState}. The
 * snapshot itself is pure data: no gameplay, network or Molang side effects, so any render pass may
 * evaluate it any number of times.
 *
 * @param deadOrDying whether the actor is dying
 * @param riptide whether an auto-spin (riptide) attack is in progress
 * @param sleeping whether the actor sleeps
 * @param swimming whether the actor is in the swimming movement mode
 * @param swimmingPose whether the actor's pose is {@code SWIMMING}
 * @param onClimbable whether the actor stands on a climbable block
 * @param flying whether the actor is in creative / spectator flight
 * @param elytraFlying whether the actor is gliding with an elytra
 * @param inWater whether the actor is in water
 * @param onGround whether the actor is supported by a surface
 * @param crouching whether the actor is crouching
 * @param sprinting whether the sprint flag is set (the flag lingers after the keys are released)
 * @param attacked whether the actor was hurt this frame
 * @param moving whether the horizontal speed exceeds the movement threshold
 * @param verticalSpeed vertical velocity in blocks per tick
 * @param riding whether the actor rides a vehicle
 * @param airborneJumpLatched whether the Host's airborne-jump latch fired for the current airborne stretch
 * @param groundSpeed horizontal speed in blocks per tick
 * @param brakingFromRun whether the current slide-to-halt came from a sprint
 * @param movementInput whether a movement key is actually held this frame; coasting to a halt after
 *     releasing the keys must not restart the walk clip, which is what made the model flick its arms
 *     twice when a sprint ended
 * @param coastingFromRun whether the current slide-to-halt started from a sprint
 */
public record LocomotionSnapshot(
        boolean deadOrDying,
        boolean riptide,
        boolean sleeping,
        boolean swimming,
        boolean swimmingPose,
        boolean onClimbable,
        boolean flying,
        boolean elytraFlying,
        boolean inWater,
        boolean onGround,
        boolean crouching,
        boolean sprinting,
        boolean attacked,
        boolean moving,
        float verticalSpeed,
        boolean riding,
        boolean airborneJumpLatched,
        float groundSpeed,
        boolean brakingFromRun,
        boolean movementInput,
        boolean coastingFromRun) {

    /**
     * Creates a snapshot without the 1.2.4+ gait detail fields, defaulting to "moving under direct
     * input, not coasting out of a run".
     *
     * @param deadOrDying whether the actor is dying
     * @param riptide whether an auto-spin attack is in progress
     * @param sleeping whether the actor sleeps
     * @param swimming whether the actor is in the swimming movement mode
     * @param swimmingPose whether the actor's pose is {@code SWIMMING}
     * @param onClimbable whether the actor stands on a climbable block
     * @param flying whether the actor is flying
     * @param elytraFlying whether the actor is gliding
     * @param inWater whether the actor is in water
     * @param onGround whether the actor is supported by a surface
     * @param crouching whether the actor is crouching
     * @param sprinting whether the sprint flag is set
     * @param attacked whether the actor was hurt
     * @param moving whether the actor moves horizontally
     * @param verticalSpeed vertical velocity in blocks per tick
     * @param riding whether the actor rides a vehicle
     */
    public LocomotionSnapshot(
            boolean deadOrDying,
            boolean riptide,
            boolean sleeping,
            boolean swimming,
            boolean swimmingPose,
            boolean onClimbable,
            boolean flying,
            boolean elytraFlying,
            boolean inWater,
            boolean onGround,
            boolean crouching,
            boolean sprinting,
            boolean attacked,
            boolean moving,
            float verticalSpeed,
            boolean riding) {
        this(deadOrDying, riptide, sleeping, swimming, swimmingPose, onClimbable,
                flying, elytraFlying, inWater, onGround, crouching, sprinting, attacked, moving, verticalSpeed, riding,
                false, 0.0f, false, true, false);
    }

    /**
     * Starts building a snapshot; the builder's defaults match a grounded, idle actor with no
     * movement input.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Explicit-argument factory for tests and hand-built snapshots. Runtime callers must sample the
     * live entity instead.
     *
     * @param deadOrDying whether the actor is dying
     * @param riptide whether an auto-spin attack is in progress
     * @param sleeping whether the actor sleeps
     * @param swimming whether the actor is in the swimming movement mode
     * @param swimmingPose whether the actor's pose is {@code SWIMMING}
     * @param onClimbable whether the actor stands on a climbable block
     * @param flying whether the actor is flying
     * @param elytraFlying whether the actor is gliding
     * @param inWater whether the actor is in water
     * @param onGround whether the actor is supported by a surface
     * @param crouching whether the actor is crouching
     * @param sprinting whether the sprint flag is set
     * @param attacked whether the actor was hurt
     * @param moving whether the actor moves horizontally
     * @param verticalSpeed vertical velocity in blocks per tick
     * @param riding whether the actor rides a vehicle
     * @return the snapshot
     */
    public static LocomotionSnapshot of(
            boolean deadOrDying,
            boolean riptide,
            boolean sleeping,
            boolean swimming,
            boolean swimmingPose,
            boolean onClimbable,
            boolean flying,
            boolean elytraFlying,
            boolean inWater,
            boolean onGround,
            boolean crouching,
            boolean sprinting,
            boolean attacked,
            boolean moving,
            float verticalSpeed,
            boolean riding) {
        return new LocomotionSnapshot(deadOrDying, riptide, sleeping, swimming, swimmingPose, onClimbable,
                flying, elytraFlying, inWater, onGround, crouching, sprinting, attacked, moving, verticalSpeed, riding,
                false, 0.0f, false, true, false);
    }

    /** Builder for {@link LocomotionSnapshot}. */
    public static final class Builder {

        private boolean deadOrDying;
        private boolean riptide;
        private boolean sleeping;
        private boolean swimming;
        private boolean swimmingPose;
        private boolean onClimbable;
        private boolean flying;
        private boolean elytraFlying;
        private boolean inWater;
        private boolean onGround;
        private boolean crouching;
        private boolean sprinting;
        private boolean attacked;
        private boolean moving;
        private float verticalSpeed;
        private boolean riding;
        private boolean airborneJumpLatched;
        private float groundSpeed;
        private boolean brakingFromRun;
        private boolean movementInput = true;
        private boolean coastingFromRun;

        private Builder() {
        }

        /**
         * Sets whether the actor is dying.
         *
         * @param deadOrDying the flag
         * @return this builder
         */
        public Builder deadOrDying(boolean deadOrDying) {
            this.deadOrDying = deadOrDying;
            return this;
        }

        /**
         * Sets whether an auto-spin attack is in progress.
         *
         * @param riptide the flag
         * @return this builder
         */
        public Builder riptide(boolean riptide) {
            this.riptide = riptide;
            return this;
        }

        /**
         * Sets whether the actor sleeps.
         *
         * @param sleeping the flag
         * @return this builder
         */
        public Builder sleeping(boolean sleeping) {
            this.sleeping = sleeping;
            return this;
        }

        /**
         * Sets whether the actor is in the swimming movement mode.
         *
         * @param swimming the flag
         * @return this builder
         */
        public Builder swimming(boolean swimming) {
            this.swimming = swimming;
            return this;
        }

        /**
         * Sets whether the actor's pose is {@code SWIMMING}.
         *
         * @param swimmingPose the flag
         * @return this builder
         */
        public Builder swimmingPose(boolean swimmingPose) {
            this.swimmingPose = swimmingPose;
            return this;
        }

        /**
         * Sets whether the actor stands on a climbable block.
         *
         * @param onClimbable the flag
         * @return this builder
         */
        public Builder onClimbable(boolean onClimbable) {
            this.onClimbable = onClimbable;
            return this;
        }

        /**
         * Sets whether the actor is flying.
         *
         * @param flying the flag
         * @return this builder
         */
        public Builder flying(boolean flying) {
            this.flying = flying;
            return this;
        }

        /**
         * Sets whether the actor is gliding.
         *
         * @param elytraFlying the flag
         * @return this builder
         */
        public Builder elytraFlying(boolean elytraFlying) {
            this.elytraFlying = elytraFlying;
            return this;
        }

        /**
         * Sets whether the actor is in water.
         *
         * @param inWater the flag
         * @return this builder
         */
        public Builder inWater(boolean inWater) {
            this.inWater = inWater;
            return this;
        }

        /**
         * Sets whether the actor is supported by a surface.
         *
         * @param onGround the flag
         * @return this builder
         */
        public Builder onGround(boolean onGround) {
            this.onGround = onGround;
            return this;
        }

        /**
         * Sets whether the actor is crouching.
         *
         * @param crouching the flag
         * @return this builder
         */
        public Builder crouching(boolean crouching) {
            this.crouching = crouching;
            return this;
        }

        /**
         * Sets whether the sprint flag is set.
         *
         * @param sprinting the flag
         * @return this builder
         */
        public Builder sprinting(boolean sprinting) {
            this.sprinting = sprinting;
            return this;
        }

        /**
         * Sets whether the actor was hurt this frame.
         *
         * @param attacked the flag
         * @return this builder
         */
        public Builder attacked(boolean attacked) {
            this.attacked = attacked;
            return this;
        }

        /**
         * Sets whether the actor moves horizontally.
         *
         * @param moving the flag
         * @return this builder
         */
        public Builder moving(boolean moving) {
            this.moving = moving;
            return this;
        }

        /**
         * Sets the vertical velocity.
         *
         * @param verticalSpeed velocity in blocks per tick
         * @return this builder
         */
        public Builder verticalSpeed(float verticalSpeed) {
            this.verticalSpeed = verticalSpeed;
            return this;
        }

        /**
         * Sets whether the actor rides a vehicle.
         *
         * @param riding the flag
         * @return this builder
         */
        public Builder riding(boolean riding) {
            this.riding = riding;
            return this;
        }

        /**
         * Sets whether the airborne-jump latch fired for the current airborne stretch.
         *
         * @param airborneJumpLatched the flag
         * @return this builder
         */
        public Builder airborneJumpLatched(boolean airborneJumpLatched) {
            this.airborneJumpLatched = airborneJumpLatched;
            return this;
        }

        /**
         * Sets the horizontal speed.
         *
         * @param groundSpeed speed in blocks per tick
         * @return this builder
         */
        public Builder groundSpeed(float groundSpeed) {
            this.groundSpeed = groundSpeed;
            return this;
        }

        /**
         * Sets whether the current slide-to-halt came from a sprint.
         *
         * @param brakingFromRun the flag
         * @return this builder
         */
        public Builder brakingFromRun(boolean brakingFromRun) {
            this.brakingFromRun = brakingFromRun;
            return this;
        }

        /**
         * Sets whether a movement key is held this frame.
         *
         * @param movementInput the flag
         * @return this builder
         */
        public Builder movementInput(boolean movementInput) {
            this.movementInput = movementInput;
            return this;
        }

        /**
         * Sets whether the current slide-to-halt started from a sprint.
         *
         * @param coastingFromRun the flag
         * @return this builder
         */
        public Builder coastingFromRun(boolean coastingFromRun) {
            this.coastingFromRun = coastingFromRun;
            return this;
        }

        /**
         * Builds the immutable snapshot.
         *
         * @return the snapshot
         */
        public LocomotionSnapshot build() {
            return new LocomotionSnapshot(deadOrDying, riptide, sleeping, swimming, swimmingPose, onClimbable,
                    flying, elytraFlying, inWater, onGround, crouching, sprinting, attacked, moving, verticalSpeed, riding,
                    airborneJumpLatched, groundSpeed, brakingFromRun, movementInput, coastingFromRun);
        }
    }
}
