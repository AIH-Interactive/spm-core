package dev.spm.core.scene.procedural;

import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.skeleton.SkeletonBinding;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-math humanoid procedural pose solver migrated from the host
 * {@code ImportedVanillaPoseController} (Sparkle-Morpher-26.3, 688 lines).
 *
 * <p>Migrated segments (host line numbers):</p>
 * <ul>
 *   <li>{@code calculatePose} swim / sit / elytra / base locomotion / sneak / fly / jump /
 *       sprint / walk / idle sway — lines 182-265.</li>
 *   <li>{@code applyVanillaLegPose} cos fallback — lines 308-321.</li>
 *   <li>{@code applyHeldItemPose} and all callees: passive hold, use pose, swing pose,
 *       generic swing, spear hold/use/thrust — lines 323-505.</li>
 *   <li>Arm/forearm setters, {@code toStoragePitch}, {@code isToolOrWeapon} — lines 397-399,
 *       537-546, 552-586.</li>
 * </ul>
 *
 * <p>Formulas are transcribed verbatim, including float operation order, so results are
 * bit-identical to the host for the same input. Nothing is optimized or re-associated.</p>
 *
 * <p>Not migrated (needs live host state): vanilla {@code PlayerModel} sampling
 * ({@code VanillaHumanoidPoseSampler}), {@code ItemStack} classification
 * ({@code InnerClassify}), {@code InputStateKey} usage/swing hand resolution,
 * {@code Player} pose/ability predicates, and the {@code fallbackOnly} write-back policy.</p>
 */
public final class ProceduralHumanoidPoseSolver {

    private static final float PI = (float) Math.PI;

    // Host ImportedVanillaPoseController constants (lines 30-47).
    private static final float GENERIC_SWING_X = 1.25f;
    private static final float GENERIC_SWING_Y = 0.35f;
    private static final float GENERIC_SWING_Z = 0.25f;
    private static final float GENERIC_SWING_RECOVERY_X = 0.35f;

    private static final float SPEAR_HOLD_ARM_X = -0.25f;
    private static final float SPEAR_HOLD_ARM_Z = 0.08f;
    private static final float SPEAR_USE_BODY_X = 0.12f;
    private static final float SPEAR_THRUST_ARM_X = 0.70f;
    private static final float SPEAR_THRUST_BODY_X = 0.15f;

    private ProceduralHumanoidPoseSolver() {
    }

    /**
     * Solves the pose without any skeleton knowledge (host-equivalent path, no side mirroring).
     *
     * @param input pure pose input
     * @return immutable pose output
     */
    public static ProceduralPoseOutput solve(ProceduralPoseInput input) {
        return solveInternal(input, false, null);
    }

    /**
     * Solves the pose and mirrors side semantics that {@code binding} reports as geometrically
     * flipped (host {@code SkeletonBinding.mirrorsPresetBone(...)} semantics).
     *
     * <p>For each mirrored side bone the Euler delta is transformed as a pseudovector across the
     * YZ plane: {@code (x, y, z) -> (x, -y, -z)}. Midline bones are untouched.</p>
     *
     * @param input   pure pose input
     * @param binding resolved skeleton binding; {@link SkeletonBinding#EMPTY} disables mirroring
     * @return immutable pose output
     */
    public static ProceduralPoseOutput solve(ProceduralPoseInput input, SkeletonBinding binding) {
        Objects.requireNonNull(binding, "binding");
        return solveInternal(input, false, binding);
    }

    /**
     * Solves the pose and mirrors every side bone across the YZ plane, for models whose left and
     * right arms are authored on opposite sides.
     *
     * @param input            pure pose input
     * @param mirrorLeftRight  {@code true} to swap left/right semantics and negate Y/Z
     * @return immutable pose output
     */
    public static ProceduralPoseOutput solve(ProceduralPoseInput input, boolean mirrorLeftRight) {
        return solveInternal(input, mirrorLeftRight, null);
    }

    private static ProceduralPoseOutput solveInternal(ProceduralPoseInput input,
                                                      boolean mirrorLeftRight,
                                                      SkeletonBinding binding) {
        Objects.requireNonNull(input, "input");
        Pose pose = new Pose();
        applyLocomotion(input, pose);
        SpearState resolvedSpear = applyHeldItemPose(input, pose);
        return toOutput(input, pose, resolvedSpear, mirrorLeftRight, binding);
    }

    // ==================== calculatePose (host lines 187-264) ====================

    private static void applyLocomotion(ProceduralPoseInput in, Pose p) {
        p.name = "idle";
        p.headX = (float) Math.toRadians(in.headPitchDeg());
        p.headY = (float) Math.toRadians(in.headYawDeg());

        float limbSwing = in.limbSwing();
        float limbSwingAmount = clamp(in.limbSwingAmount(), 0.0f, 1.0f);
        boolean moving = limbSwingAmount > 0.05f;

        if (in.swimming()) {
            p.name = "swim";
            p.bodyX = (float) Math.toRadians(-10.0f);
            p.leftArmX = cos(limbSwing * 0.333f + PI) * 1.1f * limbSwingAmount;
            p.rightArmX = cos(limbSwing * 0.333f) * 1.1f * limbSwingAmount;
            p.leftLegX = cos(limbSwing * 0.333f) * 0.9f * limbSwingAmount;
            p.rightLegX = cos(limbSwing * 0.333f + PI) * 0.9f * limbSwingAmount;
            return;
        }
        if (in.sitting()) {
            p.name = "sit";
            p.leftArmX = -0.62831855f;
            p.rightArmX = -0.62831855f;
            p.leftLegX = -1.4137167f;
            p.leftLegY = 0.31415927f;
            p.leftLegZ = 0.07853982f;
            p.rightLegX = -1.4137167f;
            p.rightLegY = -0.31415927f;
            p.rightLegZ = -0.07853982f;
            return;
        }
        if (in.fallFlying()) {
            p.name = "elytra_fly";
            p.leftArmX = 0.15f;
            p.rightArmX = 0.15f;
            p.leftArmZ = -0.25f;
            p.rightArmZ = 0.25f;
            applyVanillaLegPose(in, p, limbSwing, limbSwingAmount);
            return;
        }

        p.leftArmX = cos(limbSwing * 0.6662f + PI) * 2.0f * limbSwingAmount * 0.5f;
        p.rightArmX = cos(limbSwing * 0.6662f) * 2.0f * limbSwingAmount * 0.5f;
        p.leftLegX = cos(limbSwing * 0.6662f) * 1.4f * limbSwingAmount;
        p.rightLegX = cos(limbSwing * 0.6662f + PI) * 1.4f * limbSwingAmount;

        if (in.crouching()) {
            p.name = moving ? "sneak" : "sneaking";
            p.bodyX = 0.5f;
            p.leftArmX += 0.4f;
            p.rightArmX += 0.4f;
        } else if (in.creativeFlying()) {
            p.name = "fly";
            p.leftArmX = 0.0f;
            p.rightArmX = 0.0f;
            p.leftLegX = 0.0f;
            p.rightLegX = 0.0f;
        } else if (!in.onGround() && !in.inWater()) {
            p.name = "jump";
        } else if (in.sprinting() && moving) {
            p.name = "run";
            p.leftArmX *= 1.25f;
            p.rightArmX *= 1.25f;
            p.leftLegX *= 1.15f;
            p.rightLegX *= 1.15f;
        } else if (moving) {
            p.name = "walk";
        }

        float idleArmSway = sin(in.tick() * 0.067f) * 0.05f;
        p.leftArmZ += -0.05f + idleArmSway;
        p.rightArmZ += 0.05f - idleArmSway;
        p.leftArmX += sin(in.tick() * 0.067f) * 0.05f;
        p.rightArmX -= sin(in.tick() * 0.067f) * 0.05f;
    }

    /** Host applyVanillaLegPose (lines 308-321): sampled legs when available, cos fallback otherwise. */
    private static void applyVanillaLegPose(ProceduralPoseInput in, Pose p,
                                            float limbSwing, float limbSwingAmount) {
        if (in.vanillaLegSampleAvailable()) {
            p.leftLegX = in.vanillaLeftLegX();
            p.leftLegY = in.vanillaLeftLegY();
            p.leftLegZ = in.vanillaLeftLegZ();
            p.rightLegX = in.vanillaRightLegX();
            p.rightLegY = in.vanillaRightLegY();
            p.rightLegZ = in.vanillaRightLegZ();
            return;
        }
        p.leftLegX = toStoragePitch(cos(limbSwing * 0.6662f) * 1.4f * limbSwingAmount);
        p.rightLegX = toStoragePitch(cos(limbSwing * 0.6662f + PI) * 1.4f * limbSwingAmount);
    }

    // ==================== applyHeldItemPose (host lines 323-505) ====================

    private static SpearState applyHeldItemPose(ProceduralPoseInput in, Pose p) {
        boolean leftSpear = in.leftHandState().item() == HeldItemKind.SPEAR;
        boolean rightSpear = in.rightHandState().item() == HeldItemKind.SPEAR;
        applyPassiveHoldPose(in, p, HandSide.LEFT);
        applyPassiveHoldPose(in, p, HandSide.RIGHT);
        SpearState resolved = (leftSpear || rightSpear) ? SpearState.HOLD : SpearState.NONE;

        HandSide useHand = in.useHand();
        if (useHand != HandSide.NONE) {
            boolean spearUse = itemFor(in, useHand) == HeldItemKind.SPEAR;
            if (applyUsePose(in, p, useHand)) {
                return spearUse ? SpearState.USE : resolved;
            }
        }
        HandSide swingHand = in.swingHand();
        if (swingHand != HandSide.NONE) {
            boolean spearSwing = itemFor(in, swingHand) == HeldItemKind.SPEAR;
            if (applySwingPose(in, p, swingHand)) {
                return spearSwing ? SpearState.THRUST : resolved;
            }
        }
        return resolved;
    }

    /**
     * Host applyPassiveHoldPose (lines 362-388); the return value is unused because the
     * resolved spear state is derived from the hand item kinds directly.
     */
    private static void applyPassiveHoldPose(ProceduralPoseInput in, Pose p, HandSide side) {
        HandState state = stateFor(in, side);
        if (state.isEmpty()) {
            return;
        }
        boolean right = side == HandSide.RIGHT;
        switch (state.item()) {
            case BOW -> setArm(p, side, toStoragePitch(-0.2f), 0.0f, 0.0f);
            case CROSSBOW -> {
                if (state.charged()) {
                    setArm(p, side, toStoragePitch(-0.85f),
                            right ? -0.25f : 0.25f, right ? 0.1f : -0.1f);
                }
            }
            case SHIELD -> setArm(p, side, toStoragePitch(-0.65f), right ? -0.25f : 0.25f, 0.0f);
            case SPEAR -> addArm(p, side, SPEAR_HOLD_ARM_X, 0.0f,
                    right ? SPEAR_HOLD_ARM_Z : -SPEAR_HOLD_ARM_Z);
            default -> {
                if (state.item().isToolOrWeapon()) {
                    addArm(p, side, toStoragePitch(-0.25f), 0.0f, right ? 0.08f : -0.08f);
                }
            }
        }
    }

    /**
     * Host applyUsePose (lines 401-451).
     *
     * @return {@code true} when a use pose was applied
     */
    private static boolean applyUsePose(ProceduralPoseInput in, Pose p, HandSide arm) {
        HeldItemKind item = itemFor(in, arm);
        if (item == HeldItemKind.NONE) {
            return false;
        }
        HandSide other = arm.opposite();
        boolean right = arm == HandSide.RIGHT;
        boolean otherRight = other == HandSide.RIGHT;
        switch (item) {
            case BOW -> {
                p.name = "use_bow";
                setArm(p, arm, 1.5708f + p.headX,
                        p.headY + (right ? -0.1f : 0.1f), right ? 0.1f : -0.1f);
                setArm(p, other, 1.4708f + p.headX,
                        p.headY + (otherRight ? -0.4f : 0.4f), otherRight ? 0.25f : -0.25f);
            }
            case CROSSBOW -> {
                p.name = "use_crossbow";
                float pull = clamp(in.useTicks() / 20.0f, 0.0f, 1.0f);
                setArm(p, arm, 1.2f + p.headX,
                        p.headY + (right ? -0.35f : 0.35f), right ? 0.15f : -0.15f);
                setArm(p, other, 0.95f + p.headX,
                        p.headY + (otherRight ? -0.65f : 0.65f) * pull,
                        otherRight ? 0.25f : -0.25f);
            }
            case SHIELD -> {
                p.name = "block";
                setArm(p, arm, 1.15f, right ? -0.35f : 0.35f, 0.0f);
            }
            case SPEAR -> {
                p.name = "use_spear";
                setArm(p, arm, SPEAR_HOLD_ARM_X, 0.0f,
                        right ? SPEAR_HOLD_ARM_Z : -SPEAR_HOLD_ARM_Z);
                p.bodyX += SPEAR_USE_BODY_X;
            }
            case TRIDENT -> {
                p.name = "use_trident";
                setArm(p, arm, 3.1416f + p.headX,
                        p.headY + (right ? -0.1f : 0.1f), 0.0f);
                addForeArm(p, arm, 0.1f, 0.0f, 0.0f);
            }
            case LANCE -> {
                p.name = "use_lance";
                setArm(p, arm, 2.35f, right ? -0.35f : 0.35f, right ? 0.05f : -0.05f);
                addForeArm(p, arm, 0.15f, 0.0f, 0.0f);
            }
            default -> {
                p.name = "use_item";
                applyGenericUsePose(in, p, arm);
            }
        }
        return true;
    }

    /** Host applyGenericUsePose (lines 453-458). */
    private static void applyGenericUsePose(ProceduralPoseInput in, Pose p, HandSide arm) {
        float ticks = in.useTicks();
        float progress = clamp(ticks / 10.0f, 0.0f, 1.0f);
        float reach = in.usingItem() ? 1.0f : sin(progress * PI);
        applyGenericSwingPose(p, arm, reach, sin(progress * PI));
    }

    /**
     * Host applySwingPose (lines 460-478).
     *
     * @return {@code true} when a swing pose was applied
     */
    private static boolean applySwingPose(ProceduralPoseInput in, Pose p, HandSide arm) {
        float attack = swingProgress(in);
        if (attack <= 0.0f) {
            return false;
        }
        float swing = sin(sqrt(attack) * PI);
        float recovery = sin(attack * PI);
        if (itemFor(in, arm) == HeldItemKind.SPEAR) {
            applySpearThrustPose(p, arm, swing);
            return true;
        }
        p.name = "swing";
        applyGenericSwingPose(p, arm, swing, recovery);
        return true;
    }

    /** Host applyGenericSwingPose (lines 480-485). */
    private static void applyGenericSwingPose(Pose p, HandSide arm, float swing, float recovery) {
        boolean right = arm == HandSide.RIGHT;
        addArm(p, arm,
                GENERIC_SWING_X * swing + GENERIC_SWING_RECOVERY_X * recovery,
                right ? GENERIC_SWING_Y * swing : -GENERIC_SWING_Y * swing,
                right ? GENERIC_SWING_Z * swing : -GENERIC_SWING_Z * swing);
    }

    /** Host applySpearThrustPose (lines 499-505). */
    private static void applySpearThrustPose(Pose p, HandSide arm, float swing) {
        float ext = clamp(swing, 0.0f, 1.0f);
        boolean right = arm == HandSide.RIGHT;
        p.name = "thrust_spear";
        setArm(p, arm, SPEAR_HOLD_ARM_X + SPEAR_THRUST_ARM_X * ext, 0.0f,
                right ? SPEAR_HOLD_ARM_Z : -SPEAR_HOLD_ARM_Z);
        p.bodyX += SPEAR_THRUST_BODY_X * ext;
    }

    /**
     * Host getSwingProgress (lines 522-535): attack progress when present, otherwise swing
     * lifetime progress clamped to {@code [0,1]}.
     */
    private static float swingProgress(ProceduralPoseInput in) {
        if (in.swingProgress() > 0.0f) {
            return in.swingProgress();
        }
        return clamp(in.swingTicks() / 6.0f, 0.0f, 1.0f);
    }

    // ==================== arm setters (host lines 552-586) ====================

    private static void setArm(Pose p, HandSide side, float x, float y, float z) {
        if (side == HandSide.LEFT) {
            p.leftArmX = x;
            p.leftArmY = y;
            p.leftArmZ = z;
        } else if (side == HandSide.RIGHT) {
            p.rightArmX = x;
            p.rightArmY = y;
            p.rightArmZ = z;
        }
    }

    private static void addArm(Pose p, HandSide side, float x, float y, float z) {
        if (side == HandSide.LEFT) {
            p.leftArmX += x;
            p.leftArmY += y;
            p.leftArmZ += z;
        } else if (side == HandSide.RIGHT) {
            p.rightArmX += x;
            p.rightArmY += y;
            p.rightArmZ += z;
        }
    }

    private static void addForeArm(Pose p, HandSide side, float x, float y, float z) {
        if (side == HandSide.LEFT) {
            p.leftForeArmX += x;
            p.leftForeArmY += y;
            p.leftForeArmZ += z;
        } else if (side == HandSide.RIGHT) {
            p.rightForeArmX += x;
            p.rightForeArmY += y;
            p.rightForeArmZ += z;
        }
    }

    /** Host toStoragePitch (lines 397-399). */
    private static float toStoragePitch(float vanillaPitch) {
        return -vanillaPitch;
    }

    private static HandState stateFor(ProceduralPoseInput in, HandSide side) {
        return side == HandSide.LEFT ? in.leftHandState() : in.rightHandState();
    }

    private static HeldItemKind itemFor(ProceduralPoseInput in, HandSide side) {
        return stateFor(in, side).item();
    }

    // ==================== Mth equivalents ====================

    private static float cos(float value) {
        return (float) Math.cos(value);
    }

    private static float sin(float value) {
        return (float) Math.sin(value);
    }

    private static float sqrt(float value) {
        return (float) Math.sqrt(value);
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : Math.min(value, max);
    }

    // ==================== output ====================

    private static ProceduralPoseOutput toOutput(ProceduralPoseInput in, Pose p,
                                                 SpearState spearState,
                                                 boolean mirrorLeftRight,
                                                 SkeletonBinding binding) {
        EnumMap<BoneSemantic, float[]> eulers = new EnumMap<>(BoneSemantic.class);
        eulers.put(BoneSemantic.HEAD, new float[]{p.headX, p.headY, p.headZ});
        eulers.put(BoneSemantic.BODY, new float[]{p.bodyX, p.bodyY, p.bodyZ});
        eulers.put(BoneSemantic.LEFT_UPPER_ARM, new float[]{p.leftArmX, p.leftArmY, p.leftArmZ});
        eulers.put(BoneSemantic.RIGHT_UPPER_ARM, new float[]{p.rightArmX, p.rightArmY, p.rightArmZ});
        eulers.put(BoneSemantic.LEFT_FOREARM,
                new float[]{p.leftForeArmX, p.leftForeArmY, p.leftForeArmZ});
        eulers.put(BoneSemantic.RIGHT_FOREARM,
                new float[]{p.rightForeArmX, p.rightForeArmY, p.rightForeArmZ});
        eulers.put(BoneSemantic.LEFT_HAND, new float[]{p.leftHandX, p.leftHandY, p.leftHandZ});
        eulers.put(BoneSemantic.RIGHT_HAND, new float[]{p.rightHandX, p.rightHandY, p.rightHandZ});
        eulers.put(BoneSemantic.LEFT_UPPER_LEG, new float[]{p.leftLegX, p.leftLegY, p.leftLegZ});
        eulers.put(BoneSemantic.RIGHT_UPPER_LEG, new float[]{p.rightLegX, p.rightLegY, p.rightLegZ});
        eulers.put(BoneSemantic.LEFT_LOWER_LEG,
                new float[]{p.leftLowerLegX, p.leftLowerLegY, p.leftLowerLegZ});
        eulers.put(BoneSemantic.RIGHT_LOWER_LEG,
                new float[]{p.rightLowerLegX, p.rightLowerLegY, p.rightLowerLegZ});
        eulers.put(BoneSemantic.LEFT_FOOT, new float[]{p.leftFootX, p.leftFootY, p.leftFootZ});
        eulers.put(BoneSemantic.RIGHT_FOOT, new float[]{p.rightFootX, p.rightFootY, p.rightFootZ});

        if (mirrorLeftRight) {
            mirrorAcrossYz(eulers);
        } else if (binding != null && !binding.isEmpty()) {
            mirrorForBinding(eulers, binding);
        }

        return new ProceduralPoseOutput(eulers, p.name, spearState,
                new float[]{in.rootTranslationX(), in.rootTranslationY(), in.rootTranslationZ()});
    }

    /**
     * Mirrors side semantics across the YZ plane: swap left/right and negate Y/Z on side bones.
     * Midline bones keep their value.
     */
    private static void mirrorAcrossYz(EnumMap<BoneSemantic, float[]> eulers) {
        EnumMap<BoneSemantic, float[]> mirrored = new EnumMap<>(BoneSemantic.class);
        for (Map.Entry<BoneSemantic, float[]> entry : eulers.entrySet()) {
            BoneSemantic semantic = entry.getKey();
            float[] value = entry.getValue();
            BoneSemantic counterpart = semantic.mirroredCounterpart();
            if (semantic.isMidline()) {
                mirrored.put(semantic, value.clone());
            } else {
                mirrored.put(counterpart, new float[]{value[0], -value[1], -value[2]});
            }
        }
        eulers.clear();
        eulers.putAll(mirrored);
    }

    /** Mirrors only the roles whose resolved bone lies on the opposite geometric side. */
    private static void mirrorForBinding(EnumMap<BoneSemantic, float[]> eulers,
                                         SkeletonBinding binding) {
        for (BoneSemantic semantic : ProceduralPoseOutput.POSE_SEMANTICS) {
            String target = binding.targetOf(semantic);
            if (target == null || !binding.mirrorsSemantic(semantic, target)) {
                continue;
            }
            float[] value = eulers.get(semantic);
            if (value != null) {
                value[1] = -value[1];
                value[2] = -value[2];
            }
        }
    }

    /** Mutable working copy of the host {@code PoseValues} field set (host lines 643-687). */
    private static final class Pose {
        private String name = "idle";
        private float headX;
        private float headY;
        private float headZ;
        private float bodyX;
        private float bodyY;
        private float bodyZ;
        private float leftArmX;
        private float leftArmY;
        private float leftArmZ;
        private float leftForeArmX;
        private float leftForeArmY;
        private float leftForeArmZ;
        private float leftHandX;
        private float leftHandY;
        private float leftHandZ;
        private float rightArmX;
        private float rightArmY;
        private float rightArmZ;
        private float rightForeArmX;
        private float rightForeArmY;
        private float rightForeArmZ;
        private float rightHandX;
        private float rightHandY;
        private float rightHandZ;
        private float leftLegX;
        private float leftLegY;
        private float leftLegZ;
        private float leftLowerLegX;
        private float leftLowerLegY;
        private float leftLowerLegZ;
        private float leftFootX;
        private float leftFootY;
        private float leftFootZ;
        private float rightLegX;
        private float rightLegY;
        private float rightLegZ;
        private float rightLowerLegX;
        private float rightLowerLegY;
        private float rightLowerLegZ;
        private float rightFootX;
        private float rightFootY;
        private float rightFootZ;
    }
}
