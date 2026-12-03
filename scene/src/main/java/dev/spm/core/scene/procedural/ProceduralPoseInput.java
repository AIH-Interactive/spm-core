package dev.spm.core.scene.procedural;

import java.util.Objects;

/**
 * Pure-value input of {@link ProceduralHumanoidPoseSolver}.
 *
 * <p>Field set follows the M3 migration plan
 * ({@code docs/2026-12-03/PLAN_adaptive_engine_migration_to_spm_core.md}) and mirrors exactly
 * the host values read by {@code ImportedVanillaPoseController.calculatePose} /
 * {@code applyHeldItemPose}. Everything that requires a live {@code Player}, {@code ItemStack}
 * or {@code HostActionEvent} is flattened here by the host adapter:</p>
 *
 * <ul>
 *   <li>{@code headPitchDeg}/{@code headYawDeg} — {@code event.getModelData().headPitch} /
 *       {@code netHeadYaw} (degrees; host converts with {@code Math.toRadians}).</li>
 *   <li>{@code limbSwing}/{@code limbSwingAmount}/{@code tick} — walk animation position,
 *       speed and {@code event.getCurrentTick()}. The amount is clamped to {@code [0,1]} by
 *       the solver, like the host.</li>
 *   <li>{@code swimming}/{@code sitting}/{@code fallFlying}/{@code crouching}/
 *       {@code creativeFlying}/{@code onGround}/{@code inWater}/{@code sprinting} — the pose
 *       predicates. {@code sitting} already folds in {@code player.isPassenger()};
 *       {@code crouching} folds {@code player.getPose() == Pose.CROUCHING};
 *       {@code creativeFlying} folds {@code player.getAbilities().flying}.</li>
 *   <li>{@code mainHand} — main-hand {@link HeldItemKind} category (kept for host parity and
 *       diagnostics; the per-arm math uses {@link #leftHandState()} / {@link #rightHandState()}).</li>
 *   <li>{@code leftHandState}/{@code rightHandState} — per-arm item category + crossbow charge.</li>
 *   <li>{@code useHand}/{@code swingHand} — the hands selected by the host's
 *       {@code getActiveUseHand} / {@code getActiveSwingingHand}. {@link HandSide#NONE} means
 *       "none active".</li>
 *   <li>{@code usingItem} — {@code player.isUsingItem()} (any hand), needed by the generic use
 *       pose reach rule.</li>
 *   <li>{@code useTicks} — ticks the current use has lasted
 *       ({@code InputStateKey.getTicksUsingItem(player, partialTick)}).</li>
 *   <li>{@code swingProgress} — attack progress in {@code [0,1]} (host
 *       {@code getAttackProgress}); {@code 0} means no attack progress.</li>
 *   <li>{@code swingTicks} — raw swing lifetime ticks; the solver falls back to
 *       {@code clamp(swingTicks / 6, 0, 1)} when {@code swingProgress <= 0}, exactly like
 *       {@code getSwingProgress}.</li>
 *   <li>{@code spearState} — advisory host classification, see {@link SpearState}.</li>
 *   <li>{@code vanillaLegSampleAvailable} + {@code vanillaLeftLeg*}/{@code vanillaRightLeg*} —
 *       the optional vanilla {@code PlayerModel} leg sample used only by the elytra branch
 *       (host {@code applyVanillaLegPose}); values are already in host storage space
 *       ({@code toStoragePitch} applied). When unavailable the solver uses the vanilla
 *       {@code cos(limbSwing * 0.6662f) * 1.4f * amount} fallback.</li>
 *   <li>{@code rootTranslation*} — optional root displacement forwarded to the output. The host
 *       controller never sets it; it exists for future procedural solvers.</li>
 * </ul>
 */
public record ProceduralPoseInput(
        float headPitchDeg,
        float headYawDeg,
        float limbSwing,
        float limbSwingAmount,
        float tick,
        boolean swimming,
        boolean sitting,
        boolean fallFlying,
        boolean crouching,
        boolean creativeFlying,
        boolean onGround,
        boolean inWater,
        boolean sprinting,
        HeldItemKind mainHand,
        HandState leftHandState,
        HandState rightHandState,
        HandSide useHand,
        HandSide swingHand,
        boolean usingItem,
        float useTicks,
        float swingProgress,
        float swingTicks,
        SpearState spearState,
        boolean vanillaLegSampleAvailable,
        float vanillaLeftLegX,
        float vanillaLeftLegY,
        float vanillaLeftLegZ,
        float vanillaRightLegX,
        float vanillaRightLegY,
        float vanillaRightLegZ,
        float rootTranslationX,
        float rootTranslationY,
        float rootTranslationZ) {

    public ProceduralPoseInput {
        Objects.requireNonNull(mainHand, "mainHand");
        Objects.requireNonNull(leftHandState, "leftHandState");
        Objects.requireNonNull(rightHandState, "rightHandState");
        Objects.requireNonNull(useHand, "useHand");
        Objects.requireNonNull(swingHand, "swingHand");
        Objects.requireNonNull(spearState, "spearState");
    }

    /** Neutral standing input: no movement, no items, on the ground, tick 0. */
    public static ProceduralPoseInput idle() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Mutable builder with host-default values, for readable test and adapter construction. */
    public static final class Builder {
        private float headPitchDeg;
        private float headYawDeg;
        private float limbSwing;
        private float limbSwingAmount;
        private float tick;
        private boolean swimming;
        private boolean sitting;
        private boolean fallFlying;
        private boolean crouching;
        private boolean creativeFlying;
        private boolean onGround = true;
        private boolean inWater;
        private boolean sprinting;
        private HeldItemKind mainHand = HeldItemKind.NONE;
        private HandState leftHandState = HandState.EMPTY;
        private HandState rightHandState = HandState.EMPTY;
        private HandSide useHand = HandSide.NONE;
        private HandSide swingHand = HandSide.NONE;
        private boolean usingItem;
        private float useTicks;
        private float swingProgress;
        private float swingTicks;
        private SpearState spearState = SpearState.NONE;
        private boolean vanillaLegSampleAvailable;
        private float vanillaLeftLegX;
        private float vanillaLeftLegY;
        private float vanillaLeftLegZ;
        private float vanillaRightLegX;
        private float vanillaRightLegY;
        private float vanillaRightLegZ;
        private float rootTranslationX;
        private float rootTranslationY;
        private float rootTranslationZ;

        public Builder head(float pitchDeg, float yawDeg) {
            this.headPitchDeg = pitchDeg;
            this.headYawDeg = yawDeg;
            return this;
        }

        public Builder swing(float limbSwing, float limbSwingAmount, float tick) {
            this.limbSwing = limbSwing;
            this.limbSwingAmount = limbSwingAmount;
            this.tick = tick;
            return this;
        }

        public Builder swimming(boolean value) {
            this.swimming = value;
            return this;
        }

        public Builder sitting(boolean value) {
            this.sitting = value;
            return this;
        }

        public Builder fallFlying(boolean value) {
            this.fallFlying = value;
            return this;
        }

        public Builder crouching(boolean value) {
            this.crouching = value;
            return this;
        }

        public Builder creativeFlying(boolean value) {
            this.creativeFlying = value;
            return this;
        }

        public Builder onGround(boolean value) {
            this.onGround = value;
            return this;
        }

        public Builder inWater(boolean value) {
            this.inWater = value;
            return this;
        }

        public Builder sprinting(boolean value) {
            this.sprinting = value;
            return this;
        }

        public Builder mainHand(HeldItemKind kind) {
            this.mainHand = Objects.requireNonNull(kind, "kind");
            return this;
        }

        public Builder leftHand(HandState state) {
            this.leftHandState = Objects.requireNonNull(state, "state");
            return this;
        }

        public Builder rightHand(HandState state) {
            this.rightHandState = Objects.requireNonNull(state, "state");
            return this;
        }

        /**
         * Assigns main/off hand kinds to arms using {@code mainArmRight}.
         *
         * @param main         item kind in the player's main hand
         * @param off          item kind in the player's off hand
         * @param mainArmRight {@code true} when the player's main arm is the right arm
         */
        public Builder hands(HeldItemKind main, HeldItemKind off, boolean mainArmRight) {
            this.mainHand = Objects.requireNonNull(main, "main");
            HandState mainState = HandState.holding(main);
            HandState offState = HandState.holding(off);
            if (mainArmRight) {
                this.rightHandState = mainState;
                this.leftHandState = offState;
            } else {
                this.leftHandState = mainState;
                this.rightHandState = offState;
            }
            return this;
        }

        public Builder useHand(HandSide side) {
            this.useHand = Objects.requireNonNull(side, "side");
            return this;
        }

        public Builder swingHand(HandSide side) {
            this.swingHand = Objects.requireNonNull(side, "side");
            return this;
        }

        public Builder usingItem(boolean value) {
            this.usingItem = value;
            return this;
        }

        public Builder useTicks(float value) {
            this.useTicks = value;
            return this;
        }

        public Builder swingProgress(float value) {
            this.swingProgress = value;
            return this;
        }

        public Builder swingTicks(float value) {
            this.swingTicks = value;
            return this;
        }

        public Builder spearState(SpearState value) {
            this.spearState = Objects.requireNonNull(value, "value");
            return this;
        }

        public Builder vanillaLegSample(float leftX, float leftY, float leftZ,
                                        float rightX, float rightY, float rightZ) {
            this.vanillaLegSampleAvailable = true;
            this.vanillaLeftLegX = leftX;
            this.vanillaLeftLegY = leftY;
            this.vanillaLeftLegZ = leftZ;
            this.vanillaRightLegX = rightX;
            this.vanillaRightLegY = rightY;
            this.vanillaRightLegZ = rightZ;
            return this;
        }

        public Builder rootTranslation(float x, float y, float z) {
            this.rootTranslationX = x;
            this.rootTranslationY = y;
            this.rootTranslationZ = z;
            return this;
        }

        public ProceduralPoseInput build() {
            return new ProceduralPoseInput(
                    headPitchDeg, headYawDeg, limbSwing, limbSwingAmount, tick,
                    swimming, sitting, fallFlying, crouching, creativeFlying,
                    onGround, inWater, sprinting,
                    mainHand, leftHandState, rightHandState,
                    useHand, swingHand, usingItem, useTicks,
                    swingProgress, swingTicks, spearState,
                    vanillaLegSampleAvailable,
                    vanillaLeftLegX, vanillaLeftLegY, vanillaLeftLegZ,
                    vanillaRightLegX, vanillaRightLegY, vanillaRightLegZ,
                    rootTranslationX, rootTranslationY, rootTranslationZ);
        }
    }
}
