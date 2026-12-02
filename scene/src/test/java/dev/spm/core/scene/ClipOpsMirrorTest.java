package dev.spm.core.scene;

import dev.spm.core.api.skeleton.BoneAliasTable;
import dev.spm.core.api.skeleton.BoneNode;
import dev.spm.core.api.skeleton.BoneWeightProbe;
import dev.spm.core.api.skeleton.MissingBonePolicy;
import dev.spm.core.api.skeleton.SkeletonBinding;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Core-side mirror and retarget gate covering all 9 cases of host {@code PresetBoneMirrorTest}
 * plus {@link ClipOps#retarget} across {@link MissingBonePolicy} modes.
 */
class ClipOpsMirrorTest {

    // ---- 1..4: Side classification & mirror predicates (mirrors host PresetBoneMirrorTest) ----

    @Test
    void presetSideClassifiesVanillaReferenceFrame() {
        assertEquals(-1.0f, BoneAliasTable.presetSideOf("RightArm"));
        assertEquals(-1.0f, BoneAliasTable.presetSideOf("RightLeg"));
        assertEquals(-1.0f, BoneAliasTable.presetSideOf("right_arm"));
        assertEquals(-1.0f, BoneAliasTable.presetSideOf("ArmRight"));
        assertEquals(1.0f, BoneAliasTable.presetSideOf("LeftArm"));
        assertEquals(1.0f, BoneAliasTable.presetSideOf("LeftLowerLeg"));

        assertEquals(0.0f, BoneAliasTable.presetSideOf("Body"));
        assertEquals(0.0f, BoneAliasTable.presetSideOf("Head"));
        assertEquals(0.0f, BoneAliasTable.presetSideOf("Waist"));
        assertEquals(0.0f, BoneAliasTable.presetSideOf(""));
        assertEquals(0.0f, BoneAliasTable.presetSideOf(null));
    }

    @Test
    void mirroredModelTriggersMirrorOnlyForOppositeSides() {
        SkeletonBinding mirrored = SkeletonBinding.resolve(List.of(
                new BoneNode("rightarm", 5.0f),
                new BoneNode("leftarm", -5.0f),
                new BoneNode("rightLeg", 2.0f),
                new BoneNode("leftLeg", -2.0f),
                new BoneNode("body", 0.0f)));

        assertTrue(mirrored.mirrorsPresetBone("RightArm", "rightarm"));
        assertTrue(mirrored.mirrorsPresetBone("LeftArm", "leftarm"));
        assertTrue(mirrored.mirrorsPresetBone("LeftLeg", "leftLeg"));
        assertFalse(mirrored.mirrorsPresetBone("Body", "body"));
    }

    @Test
    void standardHumanoidDoesNotMirror() {
        SkeletonBinding standard = SkeletonBinding.resolve(List.of(
                new BoneNode("rightarm", -5.0f),
                new BoneNode("leftarm", 5.0f)));

        assertFalse(standard.mirrorsPresetBone("RightArm", "rightarm"));
        assertFalse(standard.mirrorsPresetBone("LeftArm", "leftarm"));
    }

    @Test
    void unknownSideNeverMirrors() {
        SkeletonBinding noSides = SkeletonBinding.resolve(List.of(new BoneNode("rightarm", 0.0f)));
        assertEquals(0.0f, noSides.sideOf("rightarm"));
        assertFalse(noSides.mirrorsPresetBone("RightArm", "rightarm"));
        assertFalse(noSides.mirrorsPresetBone("RightArm", "nonexistent_bone"));
        assertFalse(SkeletonBinding.EMPTY.mirrorsPresetBone("RightArm", "rightarm"));
    }

    // ---- 5..7: Transform deep copy, immutability, non-mirror rename, Molang preservation ----

    @Test
    void mirrorNegatesRotationYAndZAndPositionXWithDeepCopyAndScaleUntouched() {
        ClipOps.TrackClip source = new ClipOps.TrackClip("probe", 1.0, true, List.of(
                new ClipOps.BoneTrack(
                        "RightArm",
                        List.of(
                                new ClipOps.Keyframe(0.0, new Object[]{-140.0, 10.0, 25.0}),
                                new ClipOps.Keyframe(1.0, new Object[]{-140.0, -10.0, -25.0})),
                        List.of(new ClipOps.Keyframe(0.0, new Object[]{2.0, 3.0, 4.0})),
                        List.of(new ClipOps.Keyframe(0.0, new Object[]{1.5, 2.0, 0.5}))),
                new ClipOps.BoneTrack(
                        "Body",
                        List.of(new ClipOps.Keyframe(0.0, new Object[]{8.0, 0.0, 0.0})),
                        List.of(),
                        List.of())));

        ClipOps.TrackClip mirrored = ClipOps.mirrorAcrossYZ(source);

        ClipOps.BoneTrack arm = mirrored.bone("RightArm");
        assertNotNull(arm);
        float[] first = asFloat3(arm.rotation().get(0).post());
        assertEquals(-140.0f, first[0], 1e-4f);
        assertEquals(-10.0f, first[1], 1e-4f);
        assertEquals(-25.0f, first[2], 1e-4f);

        float[] second = asFloat3(arm.rotation().get(1).post());
        assertEquals(10.0f, second[1], 1e-4f);
        assertEquals(25.0f, second[2], 1e-4f);

        float[] pos = asFloat3(arm.position().get(0).post());
        assertEquals(-2.0f, pos[0], 1e-4f);
        assertEquals(3.0f, pos[1], 1e-4f);
        assertEquals(4.0f, pos[2], 1e-4f);

        float[] scale = asFloat3(arm.scale().get(0).post());
        assertEquals(1.5f, scale[0], 1e-4f);
        assertEquals(2.0f, scale[1], 1e-4f);
        assertEquals(0.5f, scale[2], 1e-4f);

        // Source clip must remain completely unmodified
        float[] srcFirst = asFloat3(source.bone("RightArm").rotation().get(0).post());
        assertEquals(25.0f, srcFirst[2], 1e-4f);

        // Pure numeric helpers also match
        float[] rotHelper = ClipOps.mirrorRotationDeg(-140.0f, 10.0f, 25.0f);
        assertEquals(-140.0f, rotHelper[0], 1e-6f);
        assertEquals(-10.0f, rotHelper[1], 1e-6f);
        assertEquals(-25.0f, rotHelper[2], 1e-6f);
        float[] posHelper = ClipOps.mirrorPosition(2.0f, 3.0f, 4.0f);
        assertEquals(-2.0f, posHelper[0], 1e-6f);
        assertEquals(3.0f, posHelper[1], 1e-6f);
        assertEquals(4.0f, posHelper[2], 1e-6f);
    }

    @Test
    void nonMirroredRemapOnlyRenames() {
        ClipOps.TrackClip source = new ClipOps.TrackClip("probe", 1.0, true, List.of(
                new ClipOps.BoneTrack(
                        "RightArm",
                        List.of(new ClipOps.Keyframe(0.0, new Object[]{10.0, 20.0, 30.0})),
                        List.of(),
                        List.of())));

        ClipOps.TrackClip renamed = ClipOps.remapAndMirror(source, name -> "rightarm", (preset, target) -> false);

        ClipOps.BoneTrack arm = renamed.bone("rightarm");
        assertNotNull(arm);
        float[] rot = asFloat3(arm.rotation().get(0).post());
        assertEquals(10.0f, rot[0], 1e-4f);
        assertEquals(20.0f, rot[1], 1e-4f);
        assertEquals(30.0f, rot[2], 1e-4f);
    }

    @Test
    void molangComponentsAreLeftUntouched() {
        Object[] original = new Object[]{"math.cos(query.anim_time*360)*25", 0, 25};
        ClipOps.TrackClip source = new ClipOps.TrackClip("probe", 1.0, true, List.of(
                new ClipOps.BoneTrack(
                        "RightArm",
                        List.of(new ClipOps.Keyframe(0.0, original)),
                        List.of(),
                        List.of())));

        ClipOps.TrackClip mirrored = ClipOps.mirrorAcrossYZ(source);

        Object[] rot = mirrored.bone("RightArm").rotation().get(0).post();
        assertTrue(rot[0] instanceof String);
        assertEquals("math.cos(query.anim_time*360)*25", rot[0]);
        assertEquals(25.0f, ((Number) rot[2]).floatValue(), 1e-4f);

        // Direct helper returns fresh copy and preserves numeric types
        Object[] copiedMolang = ClipOps.mirrorTriplet(original, true);
        assertNotSame(original, copiedMolang);
        assertEquals("math.cos(query.anim_time*360)*25", copiedMolang[0]);
        assertEquals(25, copiedMolang[2]);

        Object[] typedNumeric = new Object[]{10.0, 20, 30L};
        Object[] mirroredNumeric = ClipOps.mirrorTriplet(typedNumeric, true);
        assertNotSame(typedNumeric, mirroredNumeric);
        assertEquals(Double.class, mirroredNumeric[0].getClass());
        assertEquals(Integer.class, mirroredNumeric[1].getClass());
        assertEquals(Long.class, mirroredNumeric[2].getClass());
        assertEquals(10.0, mirroredNumeric[0]);
        assertEquals(-20, mirroredNumeric[1]);
        assertEquals(-30L, mirroredNumeric[2]);
    }

    // ---- 8..9: Factory Wave (extra0) and Fly regressions ----

    @Test
    void factoryWaveClipStopsMirroringAfterRemap() {
        ClipOps.TrackClip source = new ClipOps.TrackClip("extra0", 1.0, true, List.of(
                new ClipOps.BoneTrack(
                        "RightArm",
                        List.of(
                                new ClipOps.Keyframe(0.0, new Object[]{-140.0, 0.0, 0.0}),
                                new ClipOps.Keyframe(0.25, new Object[]{-140.0, 0.0, 25.0}),
                                new ClipOps.Keyframe(0.5, new Object[]{-140.0, 0.0, 0.0}),
                                new ClipOps.Keyframe(0.75, new Object[]{-140.0, 0.0, 25.0}),
                                new ClipOps.Keyframe(1.0, new Object[]{-140.0, 0.0, 0.0})),
                        List.of(),
                        List.of())));
        SkeletonBinding mirrored = SkeletonBinding.resolve(List.of(new BoneNode("rightarm", 5.0f)));

        ClipOps.TrackClip out = ClipOps.retarget(source, mirrored, MissingBonePolicy.SKIP);

        ClipOps.BoneTrack arm = out.bone("rightarm");
        assertNotNull(arm);
        assertEquals(-140.0f, asFloat3(arm.rotation().get(0).post())[0], 1e-4f);
        assertEquals(-25.0f, asFloat3(arm.rotation().get(1).post())[2], 1e-4f);
        assertEquals(0.0f, asFloat3(arm.rotation().get(2).post())[2], 1e-4f);
        assertEquals(-25.0f, asFloat3(arm.rotation().get(3).post())[2], 1e-4f);
    }

    @Test
    void factoryFlyClipLegsSplayOutwardAfterRemap() {
        ClipOps.TrackClip source = new ClipOps.TrackClip("fly", 1.0, true, List.of(
                new ClipOps.BoneTrack(
                        "LeftLeg",
                        List.of(
                                new ClipOps.Keyframe(0.0, new Object[]{25.0, 0.0, 5.0}),
                                new ClipOps.Keyframe(0.5, new Object[]{30.0, 0.0, 8.0}),
                                new ClipOps.Keyframe(1.0, new Object[]{25.0, 0.0, 5.0})),
                        List.of(),
                        List.of()),
                new ClipOps.BoneTrack(
                        "RightLeg",
                        List.of(
                                new ClipOps.Keyframe(0.0, new Object[]{25.0, 0.0, -5.0}),
                                new ClipOps.Keyframe(0.5, new Object[]{30.0, 0.0, -8.0}),
                                new ClipOps.Keyframe(1.0, new Object[]{25.0, 0.0, -5.0})),
                        List.of(),
                        List.of())));
        SkeletonBinding mirrored = SkeletonBinding.resolve(List.of(
                new BoneNode("leftLeg", -2.0f),
                new BoneNode("rightLeg", 2.0f)));

        ClipOps.TrackClip out = ClipOps.retarget(source, mirrored, MissingBonePolicy.SKIP);

        assertEquals(-5.0f, asFloat3(out.bone("leftLeg").rotation().get(0).post())[2], 1e-4f);
        assertEquals(-8.0f, asFloat3(out.bone("leftLeg").rotation().get(1).post())[2], 1e-4f);
        assertEquals(5.0f, asFloat3(out.bone("rightLeg").rotation().get(0).post())[2], 1e-4f);
        assertEquals(8.0f, asFloat3(out.bone("rightLeg").rotation().get(1).post())[2], 1e-4f);
        assertEquals(25.0f, asFloat3(out.bone("leftLeg").rotation().get(0).post())[0], 1e-4f);
    }

    // ---- Core AnimationClip mirror & retarget with MissingBonePolicy ----

    @Test
    void animationClipMirrorAndRetargetRespectAllPolicies() {
        Map<String, KeyframeCurve> curves = new LinkedHashMap<>();
        curves.put("RightArm.rotation.x", curve(0.0, -140.0, 0.5, -140.0));
        curves.put("RightArm.rotation.z", curve(0.0, 0.0, 0.5, 25.0));
        curves.put("RightArm.position.x", curve(0.0, 2.0, 0.5, 4.0));
        curves.put("RightArm.scale.x", curve(0.0, 1.5, 0.5, 1.5));
        curves.put("RightForeArm.rotation.z", curve(0.0, 15.0, 0.5, 30.0));
        curves.put("LeftArm.rotation.z", curve(0.0, 12.0, 0.5, 18.0));

        AnimationClip clip = new AnimationClip("wave", 1.0, true, curves, List.of());

        // Whole-clip mirrorAcrossYZ
        AnimationClip mirroredAll = ClipOps.mirrorAcrossYZ(clip);
        assertEquals(-140.0, mirroredAll.curves().get("RightArm.rotation.x").sample(0.5), 1e-6);
        assertEquals(-25.0, mirroredAll.curves().get("RightArm.rotation.z").sample(0.5), 1e-6);
        assertEquals(-4.0, mirroredAll.curves().get("RightArm.position.x").sample(0.5), 1e-6);
        assertEquals(1.5, mirroredAll.curves().get("RightArm.scale.x").sample(0.5), 1e-6);
        // Source untouched
        assertEquals(25.0, clip.curves().get("RightArm.rotation.z").sample(0.5), 1e-6);

        // Skeleton missing RightForeArm and LeftArm, with mirrored rightarm (+X)
        SkeletonBinding mirroredRightOnly = SkeletonBinding.resolve(List.of(
                new BoneNode("rightarm", 5.0f)));

        // SKIP: keeps rightarm (mirrored), drops RightForeArm and LeftArm
        AnimationClip skipped = ClipOps.retarget(clip, mirroredRightOnly, MissingBonePolicy.SKIP);
        assertEquals(-25.0, skipped.curves().get("rightarm.rotation.z").sample(0.5), 1e-6);
        assertEquals(-4.0, skipped.curves().get("rightarm.position.x").sample(0.5), 1e-6);
        assertEquals(1.5, skipped.curves().get("rightarm.scale.x").sample(0.5), 1e-6);
        assertNull(skipped.curves().get("LeftArm.rotation.z"));

        // FALLBACK_ANCESTOR: direct RightArm beats fallback RightForeArm when both target rightarm
        AnimationClip ancestorDirectWins = ClipOps.retarget(clip, mirroredRightOnly, MissingBonePolicy.FALLBACK_ANCESTOR);
        assertEquals(-25.0, ancestorDirectWins.curves().get("rightarm.rotation.z").sample(0.5), 1e-6);

        // FALLBACK_ANCESTOR when only RightForeArm is animated -> falls back onto rightarm (and mirrors!)
        AnimationClip forearmOnly = new AnimationClip("forearm", 1.0, false,
                Map.of("RightForeArm.rotation.z", curve(0.0, 15.0, 0.5, 30.0)), List.of());
        AnimationClip ancestorRetargeted = ClipOps.retarget(forearmOnly, mirroredRightOnly, MissingBonePolicy.FALLBACK_ANCESTOR);
        assertEquals(-30.0, ancestorRetargeted.curves().get("rightarm.rotation.z").sample(0.5), 1e-6);

        // MIRRORED_COUNTERPART on standard humanoid missing LeftArm -> maps LeftArm onto rightarm (-X) with mirror!
        SkeletonBinding standardRightOnly = SkeletonBinding.resolve(List.of(new BoneNode("rightarm", -5.0f)));
        AnimationClip leftArmOnly = new AnimationClip("left", 1.0, false,
                Map.of("LeftArm.rotation.z", curve(0.0, 12.0, 0.5, 18.0)), List.of());
        AnimationClip counterpart = ClipOps.retarget(leftArmOnly, standardRightOnly, MissingBonePolicy.MIRRORED_COUNTERPART);
        assertEquals(-18.0, counterpart.curves().get("rightarm.rotation.z").sample(0.5), 1e-6);

        // KEEP_BIND_IF_WEIGHTED with weighted ancestor suppresses fallback retargeting (keeps bind pose)
        BoneWeightProbe weightedRightArm = bone -> "rightarm".equals(bone);
        SkeletonBinding weightedBinding = SkeletonBinding.resolve(List.of(new BoneNode("rightarm", -5.0f)), weightedRightArm);
        AnimationClip keepBind = ClipOps.retarget(forearmOnly, weightedBinding, MissingBonePolicy.KEEP_BIND_IF_WEIGHTED);
        assertTrue(keepBind.curves().isEmpty(), "KEEP_BIND_IF_WEIGHTED must not overwrite weighted ancestor");
    }

    private static KeyframeCurve curve(double t0, double v0, double t1, double v1) {
        return new KeyframeCurve(
                List.of(new KeyframeCurve.Key(t0, v0), new KeyframeCurve.Key(t1, v1)),
                KeyframeCurve.Interpolation.LINEAR);
    }

    private static float[] asFloat3(Object[] data) {
        return new float[]{
                ((Number) data[0]).floatValue(),
                ((Number) data[1]).floatValue(),
                ((Number) data[2]).floatValue()};
    }
}
