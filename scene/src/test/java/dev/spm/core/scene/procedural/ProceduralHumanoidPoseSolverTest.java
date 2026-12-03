package dev.spm.core.scene.procedural;

import dev.spm.core.api.skeleton.BoneNode;
import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.skeleton.SkeletonBinding;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks {@link ProceduralHumanoidPoseSolver} to the host
 * {@code ImportedVanillaPoseController.calculatePose} / {@code applyHeldItemPose} formulas.
 *
 * <p>Expected numbers were hand-derived from the host source (lines 182-265 / 323-505) with
 * float32 arithmetic and are asserted at {@code 1e-6} tolerance. Idle, walk, sprint, sneak,
 * swim, elytra, sword hold and two-handed bow use are the eight required cases; spear thrust,
 * mirroring and immutability are covered additionally.</p>
 */
class ProceduralHumanoidPoseSolverTest {

    private static final float DELTA = 1e-6f;

    private static void assertEuler(ProceduralPoseOutput out, BoneSemantic semantic,
                                    float x, float y, float z) {
        float[] actual = out.eulerFor(semantic);
        assertEquals(x, actual[0], DELTA, semantic + " x");
        assertEquals(y, actual[1], DELTA, semantic + " y");
        assertEquals(z, actual[2], DELTA, semantic + " z");
    }

    /** Idle: only head pitch/yaw plus the tick-0 idle arm sway. */
    @Test
    void idlePoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(10.0f, 20.0f)
                .swing(0.0f, 0.0f, 0.0f)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("idle", out.poseName());
        assertEuler(out, BoneSemantic.HEAD, 0.174532920f, 0.349065840f, 0.0f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, 0.0f, 0.0f, -0.050000001f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 0.0f, 0.0f, 0.050000001f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_LEG, 0.0f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_LEG, 0.0f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.BODY, 0.0f, 0.0f, 0.0f);
        assertEquals(ProceduralPoseOutput.POSE_SEMANTICS.size(), out.eulers().size());
    }

    /** Walk: cos arm/leg swing, then the tick-based idle sway. */
    @Test
    void walkPoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(1.0f, 0.8f, 7.0f)
                .onGround(true)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("walk", out.poseName());
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, -0.606340885f, 0.0f, -0.027400276f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 0.606340945f, 0.0f, 0.027400276f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_LEG, 0.880516946f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_LEG, -0.880516827f, 0.0f, 0.0f);
    }

    /** Sprint: walk formula scaled by 1.25 on arms and 1.15 on legs, pose name {@code run}. */
    @Test
    void sprintPoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(2.0f, 1.0f, 13.0f)
                .sprinting(true)
                .onGround(true)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("run", out.poseName());
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, -0.256931901f, 0.0f, -0.011751331f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 0.256932139f, 0.0f, 0.011751331f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_LEG, 0.380192876f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_LEG, -0.380192548f, 0.0f, 0.0f);
    }

    /** Sneak: body pitch +0.5 and both arms +0.4 on top of the walk swing. */
    @Test
    void sneakPoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(0.5f, 0.2f, 3.0f)
                .crouching(true)
                .onGround(true)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("sneak", out.poseName());
        assertEuler(out, BoneSemantic.BODY, 0.5f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, 0.220975831f, 0.0f, -0.040017534f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 0.579024196f, 0.0f, 0.040017534f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_LEG, 0.264609307f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_LEG, -0.264609307f, 0.0f, 0.0f);
    }

    /** Swim: -10 deg body pitch, slow 0.333 swing, and no idle arm sway (early return). */
    @Test
    void swimPoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(1.2f, 0.7f, 5.0f)
                .swimming(true)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("swim", out.poseName());
        assertEuler(out, BoneSemantic.BODY, -0.174532920f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, -0.709336817f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 0.709336817f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_LEG, 0.580366492f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_LEG, -0.580366492f, 0.0f, 0.0f);
    }

    /** Elytra: fixed arm sweep, vanilla leg fallback when no sample is supplied. */
    @Test
    void fallFlyingPoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(0.9f, 0.6f, 0.0f)
                .fallFlying(true)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("elytra_fly", out.poseName());
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, 0.150000006f, 0.0f, -0.250000000f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 0.150000006f, 0.0f, 0.250000000f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_LEG, -0.693481088f, 0.0f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_LEG, 0.693481028f, 0.0f, 0.0f);
    }

    /** Elytra with a vanilla leg sample: sampled legs replace the cos fallback verbatim. */
    @Test
    void fallFlyingPrefersVanillaLegSample() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .swing(0.9f, 0.6f, 0.0f)
                .fallFlying(true)
                .vanillaLegSample(-0.31f, 0.02f, 0.03f, 0.41f, -0.04f, -0.05f)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEuler(out, BoneSemantic.LEFT_UPPER_LEG, -0.31f, 0.02f, 0.03f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_LEG, 0.41f, -0.04f, -0.05f);
    }

    /** Sword in the right hand: passive hold adds +0.25 pitch / +0.08 Z after the idle sway. */
    @Test
    void swordHoldPoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(0.0f, 0.0f, 2.0f)
                .hands(HeldItemKind.SWORD, HeldItemKind.NONE, true)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("idle", out.poseName());
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, 0.006679967f, 0.0f, -0.043320034f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 0.243320033f, 0.0f, 0.123320028f);
    }

    /** Two-handed bow use: both arms are overwritten by the use pose, head-relative. */
    @Test
    void bowUsePoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(15.0f, 5.0f)
                .swing(0.0f, 0.0f, 0.0f)
                .hands(HeldItemKind.BOW, HeldItemKind.NONE, true)
                .useHand(HandSide.RIGHT)
                .usingItem(true)
                .useTicks(10.0f)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("use_bow", out.poseName());
        assertEuler(out, BoneSemantic.HEAD, 0.261799395f, 0.087266460f, 0.0f);
        assertEuler(out, BoneSemantic.RIGHT_UPPER_ARM, 1.832599401f, -0.012733540f, 0.100000001f);
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, 1.732599497f, 0.487266460f, -0.250000000f);
    }

    /** Spear thrust uses the swing-tick fallback (3 ticks -> 0.5 progress) and +0.15 body lean. */
    @Test
    void spearThrustPoseMatchesHost() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(0.0f, 0.0f, 0.0f)
                .hands(HeldItemKind.SPEAR, HeldItemKind.NONE, false)
                .swingHand(HandSide.LEFT)
                .swingTicks(3.0f)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input);

        assertEquals("thrust_spear", out.poseName());
        assertEquals(SpearState.THRUST, out.spearState());
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, 0.306985199f, 0.0f, -0.079999998f);
        assertEuler(out, BoneSemantic.BODY, 0.119353950f, 0.0f, 0.0f);
    }

    /** A bone resolved onto the opposite geometric side gets Y/Z negated (YZ-plane mirror). */
    @Test
    void bindingMirrorsFlippedSideBones() {
        SkeletonBinding binding = SkeletonBinding.resolve(List.of(
                new BoneNode("head", 0.0f),
                new BoneNode("leftarm", -1.0f),
                new BoneNode("rightarm", -1.0f)));

        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .head(0.0f, 0.0f)
                .swing(1.0f, 0.8f, 0.0f)
                .onGround(true)
                .build();

        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(input, binding);

        // leftarm sits on -X although it is the LEFT semantic: its Z is flipped.
        assertEquals(0.05f, out.eulerFor(BoneSemantic.LEFT_UPPER_ARM)[2], DELTA);
        assertTrue(binding.mirrorsSemantic(BoneSemantic.LEFT_UPPER_ARM, "leftarm"));
        assertFalse(binding.mirrorsSemantic(BoneSemantic.RIGHT_UPPER_ARM, "rightarm"));
    }

    /** Explicit left/right mirror swaps sides and negates Y/Z on every side bone. */
    @Test
    void explicitMirrorSwapsSides() {
        ProceduralPoseInput input = ProceduralPoseInput.builder()
                .swing(1.0f, 0.8f, 0.0f)
                .onGround(true)
                .build();

        ProceduralPoseOutput mirrored = ProceduralHumanoidPoseSolver.solve(input, true);

        assertEuler(mirrored, BoneSemantic.LEFT_UPPER_ARM, 0.628940642f, 0.0f, -0.050000001f);
        assertEuler(mirrored, BoneSemantic.RIGHT_UPPER_ARM, -0.628940642f, 0.0f, 0.050000001f);
        assertEuler(mirrored, BoneSemantic.HEAD, 0.0f, 0.0f, 0.0f);
    }

    /** Outputs are immutable snapshots: mutating an accessor result must not leak back. */
    @Test
    void outputIsImmutableSnapshot() {
        ProceduralPoseOutput out = ProceduralHumanoidPoseSolver.solve(ProceduralPoseInput.idle());
        float[] first = out.eulerFor(BoneSemantic.LEFT_UPPER_ARM);
        first[0] = 99.0f;
        first[1] = 99.0f;
        first[2] = 99.0f;
        assertEuler(out, BoneSemantic.LEFT_UPPER_ARM, 0.0f, 0.0f, -0.05f);
    }
}
