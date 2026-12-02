package dev.spm.core.api.skeleton;

import dev.spm.core.api.Skeleton;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Parity gate locking {@link BoneAliasTable} and {@link SkeletonBinding} against all four
 * historical host bone alias tables, camelCase variants, all {@link MissingBonePolicy} modes,
 * and the {@code pillager.banner} skeleton fixture.
 */
class SkeletonBindingAliasParityTest {

    // ---- 1. Host PRESET_BONE_SEMANTICS (all 27 entries) ----

    @Test
    void matchesAll27HostPresetBoneSemantics() {
        Map<String, BoneSemantic> expected = new LinkedHashMap<>();
        expected.put("head", BoneSemantic.HEAD);
        expected.put("allhead", BoneSemantic.HEAD);
        expected.put("body", BoneSemantic.BODY);
        expected.put("waist", BoneSemantic.WAIST); // dedicated WAIST role; falls back to/from BODY
        expected.put("torso", BoneSemantic.BODY);
        expected.put("upperbody", BoneSemantic.BODY);
        expected.put("chest", BoneSemantic.BODY);
        expected.put("leftarm", BoneSemantic.LEFT_UPPER_ARM);
        expected.put("rightarm", BoneSemantic.RIGHT_UPPER_ARM);
        expected.put("armleft", BoneSemantic.LEFT_UPPER_ARM);
        expected.put("armright", BoneSemantic.RIGHT_UPPER_ARM);
        expected.put("leftforearm", BoneSemantic.LEFT_FOREARM);
        expected.put("rightforearm", BoneSemantic.RIGHT_FOREARM);
        expected.put("lefthand", BoneSemantic.LEFT_HAND);
        expected.put("righthand", BoneSemantic.RIGHT_HAND);
        expected.put("leftleg", BoneSemantic.LEFT_UPPER_LEG);
        expected.put("rightleg", BoneSemantic.RIGHT_UPPER_LEG);
        expected.put("legleft", BoneSemantic.LEFT_UPPER_LEG);
        expected.put("legright", BoneSemantic.RIGHT_UPPER_LEG);
        expected.put("leftlowerleg", BoneSemantic.LEFT_LOWER_LEG);
        expected.put("rightlowerleg", BoneSemantic.RIGHT_LOWER_LEG);
        expected.put("leftfoot", BoneSemantic.LEFT_FOOT);
        expected.put("rightfoot", BoneSemantic.RIGHT_FOOT);
        expected.put("leftitem", BoneSemantic.LEFT_ITEM);   // distinct from LEFT_HAND_LOCATOR per §2.1
        expected.put("rightitem", BoneSemantic.RIGHT_ITEM); // distinct from RIGHT_HAND_LOCATOR per §2.1
        expected.put("lefthandlocator", BoneSemantic.LEFT_HAND_LOCATOR);
        expected.put("righthandlocator", BoneSemantic.RIGHT_HAND_LOCATOR);

        assertEquals(27, expected.size(), "All 27 host PRESET_BONE_SEMANTICS entries must be covered");
        for (Map.Entry<String, BoneSemantic> entry : expected.entrySet()) {
            assertEquals(entry.getValue(), BoneAliasTable.semanticOf(entry.getKey()),
                    "Preset alias mismatch for: " + entry.getKey());
        }
    }

    // ---- 2. Host FIRST_PERSON_WEAPON_ARM_* (all 30 direct + 26 normalized entries) ----

    @Test
    void matchesAll56HostFirstPersonWeaponArmTargets() {
        Map<String, String> direct30 = new LinkedHashMap<>();
        direct30.put("LeftArm", "LeftArm");
        direct30.put("LeftForeArm", "LeftForeArm");
        direct30.put("LeftHand", "LeftHand");
        direct30.put("LeftHandLocator", "LeftHandLocator");
        direct30.put("LeftItem", "LeftHandLocator");
        direct30.put("RightArm", "RightArm");
        direct30.put("RightForeArm", "RightForeArm");
        direct30.put("RightHand", "RightHand");
        direct30.put("RightHandLocator", "RightHandLocator");
        direct30.put("RightItem", "RightHandLocator");
        direct30.put("leftArm", "LeftArm");
        direct30.put("leftarm", "LeftArm");
        direct30.put("leftForeArm", "LeftForeArm");
        direct30.put("leftforearm", "LeftForeArm");
        direct30.put("leftHand", "LeftHand");
        direct30.put("lefthand", "LeftHand");
        direct30.put("leftHandLocator", "LeftHandLocator");
        direct30.put("lefthandlocator", "LeftHandLocator");
        direct30.put("leftItem", "LeftHandLocator");
        direct30.put("leftitem", "LeftHandLocator");
        direct30.put("rightArm", "RightArm");
        direct30.put("rightarm", "RightArm");
        direct30.put("rightForeArm", "RightForeArm");
        direct30.put("rightforearm", "RightForeArm");
        direct30.put("rightHand", "RightHand");
        direct30.put("righthand", "RightHand");
        direct30.put("rightHandLocator", "RightHandLocator");
        direct30.put("righthandlocator", "RightHandLocator");
        direct30.put("rightItem", "RightHandLocator");
        direct30.put("rightitem", "RightHandLocator");
        assertEquals(30, direct30.size());

        Map<String, String> normalized26 = new LinkedHashMap<>();
        normalized26.put("leftarm", "LeftArm");
        normalized26.put("leftupperarm", "LeftArm");
        normalized26.put("leftuparm", "LeftArm");
        normalized26.put("leftshoulder", "LeftArm");
        normalized26.put("leftbicep", "LeftArm");
        normalized26.put("leftforearm", "LeftForeArm");
        normalized26.put("leftlowerarm", "LeftForeArm");
        normalized26.put("leftelbow", "LeftForeArm");
        normalized26.put("lefthand", "LeftHand");
        normalized26.put("leftwrist", "LeftHand");
        normalized26.put("leftpalm", "LeftHand");
        normalized26.put("lefthandlocator", "LeftHandLocator");
        normalized26.put("leftitem", "LeftHandLocator");
        normalized26.put("rightarm", "RightArm");
        normalized26.put("rightupperarm", "RightArm");
        normalized26.put("rightuparm", "RightArm");
        normalized26.put("rightshoulder", "RightArm");
        normalized26.put("rightbicep", "RightArm");
        normalized26.put("rightforearm", "RightForeArm");
        normalized26.put("rightlowerarm", "RightForeArm");
        normalized26.put("rightelbow", "RightForeArm");
        normalized26.put("righthand", "RightHand");
        normalized26.put("rightwrist", "RightHand");
        normalized26.put("rightpalm", "RightHand");
        normalized26.put("righthandlocator", "RightHandLocator");
        normalized26.put("rightitem", "RightHandLocator");
        assertEquals(26, normalized26.size());

        for (Map.Entry<String, String> entry : direct30.entrySet()) {
            assertEquals(entry.getValue(), BoneAliasTable.firstPersonArmTarget(entry.getKey()),
                    "Direct FP arm target mismatch for: " + entry.getKey());
        }
        for (Map.Entry<String, String> entry : normalized26.entrySet()) {
            assertEquals(entry.getValue(), BoneAliasTable.firstPersonArmTarget(entry.getKey()),
                    "Normalized FP arm target mismatch for: " + entry.getKey());
        }
        // Non-arm bones return null
        assertNull(BoneAliasTable.firstPersonArmTarget("Head"));
        assertNull(BoneAliasTable.firstPersonArmTarget("Body"));
        assertNull(BoneAliasTable.firstPersonArmTarget("LeftLeg"));
    }

    // ---- 3. Host ModelAssemblyFactory.buildSemanticSkeleton (16 roles) ----

    @Test
    void matchesAll16HostBuildSemanticSkeletonRoles() {
        Map<BoneSemantic, List<String>> hostRoles = new LinkedHashMap<>();
        hostRoles.put(BoneSemantic.HEAD, List.of("head", "allhead", "vanillahead"));
        hostRoles.put(BoneSemantic.BODY, List.of("body", "torso", "chest", "upperbody", "vanillabody"));
        hostRoles.put(BoneSemantic.LEFT_UPPER_ARM, List.of("leftarm", "leftupperarm", "leftshoulder", "vanillaleftarm", "armleft"));
        hostRoles.put(BoneSemantic.RIGHT_UPPER_ARM, List.of("rightarm", "rightupperarm", "rightshoulder", "vanillarightarm", "armright"));
        hostRoles.put(BoneSemantic.LEFT_FOREARM, List.of("leftforearm", "leftlowerarm", "leftelbow"));
        hostRoles.put(BoneSemantic.RIGHT_FOREARM, List.of("rightforearm", "rightlowerarm", "rightelbow"));
        hostRoles.put(BoneSemantic.LEFT_HAND, List.of("lefthand", "leftwrist", "leftpalm"));
        hostRoles.put(BoneSemantic.RIGHT_HAND, List.of("righthand", "rightwrist", "rightpalm"));
        hostRoles.put(BoneSemantic.LEFT_UPPER_LEG, List.of("leftleg", "leftupperleg", "leftthigh", "vanillaleftleg", "legleft"));
        hostRoles.put(BoneSemantic.RIGHT_UPPER_LEG, List.of("rightleg", "rightupperleg", "rightthigh", "vanillarightleg", "legright"));
        hostRoles.put(BoneSemantic.LEFT_LOWER_LEG, List.of("leftlowerleg", "leftshin", "leftcalf"));
        hostRoles.put(BoneSemantic.RIGHT_LOWER_LEG, List.of("rightlowerleg", "rightshin", "rightcalf"));
        hostRoles.put(BoneSemantic.LEFT_FOOT, List.of("leftfoot", "leftboot"));
        hostRoles.put(BoneSemantic.RIGHT_FOOT, List.of("rightfoot", "rightboot"));
        hostRoles.put(BoneSemantic.LEFT_HAND_LOCATOR, List.of("lefthandlocator"));
        hostRoles.put(BoneSemantic.RIGHT_HAND_LOCATOR, List.of("righthandlocator"));

        assertEquals(16, hostRoles.size());
        for (Map.Entry<BoneSemantic, List<String>> entry : hostRoles.entrySet()) {
            BoneSemantic role = entry.getKey();
            List<String> coreAliases = BoneAliasTable.aliasesFor(role);
            for (String alias : entry.getValue()) {
                assertTrue(coreAliases.contains(alias),
                        "Missing alias '" + alias + "' for role " + role);
                assertEquals(role, BoneAliasTable.semanticOf(alias));
            }
        }
        // Verify waist-only skeleton resolves BODY via FALLBACK_ANCESTOR
        SkeletonBinding waistOnly = SkeletonBinding.resolve(List.of(new BoneNode("Waist", 0.0f)));
        assertEquals("Waist", waistOnly.targetOf(BoneSemantic.WAIST));
        SkeletonBinding.Resolution bodyRes = waistOnly.resolveTarget(BoneSemantic.BODY, MissingBonePolicy.FALLBACK_ANCESTOR);
        assertTrue(bodyRes.isResolved());
        assertEquals("Waist", bodyRes.targetBone());
        assertEquals(BoneSemantic.WAIST, bodyRes.resolvedSemantic());
    }

    // ---- 4. Host ImportedVanillaPoseController (all 14 *_NAMES arrays) ----

    @Test
    void matchesAll14ImportedVanillaPoseControllerArrays() {
        Map<BoneSemantic, String[]> controllerArrays = new LinkedHashMap<>();
        controllerArrays.put(BoneSemantic.HEAD, new String[]{"head", "allhead", "vanillahead"});
        controllerArrays.put(BoneSemantic.BODY, new String[]{"body", "torso", "chest", "upperbody", "vanillabody"});
        controllerArrays.put(BoneSemantic.LEFT_UPPER_ARM, new String[]{"leftarm", "leftupperarm", "leftshoulder", "vanillaleftarm"});
        controllerArrays.put(BoneSemantic.RIGHT_UPPER_ARM, new String[]{"rightarm", "rightupperarm", "rightshoulder", "vanillarightarm"});
        controllerArrays.put(BoneSemantic.LEFT_FOREARM, new String[]{"leftforearm", "leftlowerarm", "leftelbow"});
        controllerArrays.put(BoneSemantic.RIGHT_FOREARM, new String[]{"rightforearm", "rightlowerarm", "rightelbow"});
        controllerArrays.put(BoneSemantic.LEFT_HAND, new String[]{"lefthand", "leftwrist", "leftpalm"});
        controllerArrays.put(BoneSemantic.RIGHT_HAND, new String[]{"righthand", "rightwrist", "rightpalm"});
        controllerArrays.put(BoneSemantic.LEFT_UPPER_LEG, new String[]{"leftleg", "leftupperleg", "leftthigh", "vanillaleftleg"});
        controllerArrays.put(BoneSemantic.RIGHT_UPPER_LEG, new String[]{"rightleg", "rightupperleg", "rightthigh", "vanillarightleg"});
        controllerArrays.put(BoneSemantic.LEFT_LOWER_LEG, new String[]{"leftlowerleg", "leftshin", "leftcalf"});
        controllerArrays.put(BoneSemantic.RIGHT_LOWER_LEG, new String[]{"rightlowerleg", "rightshin", "rightcalf"});
        controllerArrays.put(BoneSemantic.LEFT_FOOT, new String[]{"leftfoot", "leftboot"});
        controllerArrays.put(BoneSemantic.RIGHT_FOOT, new String[]{"rightfoot", "rightboot"});

        assertEquals(14, controllerArrays.size());
        for (Map.Entry<BoneSemantic, String[]> entry : controllerArrays.entrySet()) {
            for (String alias : entry.getValue()) {
                assertEquals(entry.getKey(), BoneAliasTable.semanticOf(alias),
                        "ImportedVanillaPoseController alias mismatch: " + alias);
            }
        }
    }

    // ---- 5. CamelCase and punctuation normalization ----

    @Test
    void normalizesCamelCaseAndPunctuation() {
        assertEquals("rightitem", BoneAliasTable.normalize("rightItem"));
        assertEquals("leftleg", BoneAliasTable.normalize("leftLeg"));
        assertEquals("rightupperarm", BoneAliasTable.normalize("Right_Upper-Arm"));
        assertEquals("", BoneAliasTable.normalize(""));
        assertEquals("", BoneAliasTable.normalize(null));
        assertEquals("", BoneAliasTable.normalize("___---"));

        assertEquals(BoneSemantic.RIGHT_ITEM, BoneAliasTable.semanticOf("rightItem"));
        assertEquals(BoneSemantic.LEFT_UPPER_LEG, BoneAliasTable.semanticOf("leftLeg"));
        assertEquals(BoneSemantic.LEFT_UPPER_ARM, BoneAliasTable.semanticOf("left_up_arm"));
        assertEquals(BoneSemantic.RIGHT_UPPER_ARM, BoneAliasTable.semanticOf("RightBicep"));
        assertEquals(BoneSemantic.LEFT_UPPER_ARM, BoneAliasTable.semanticOf("Vanilla_Left_Arm"));
    }

    // ---- 6. All 5 MissingBonePolicy modes + BoneWeightProbe + locator chain ----

    @Test
    void missingBonePoliciesAndWeightProbeWorkDeterministically() {
        assertEquals(5, MissingBonePolicy.values().length);
        List<BoneNode> nodes = List.of(
                new BoneNode("root", null, 0.0f),
                new BoneNode("body", "root", 0.0f),
                new BoneNode("head", "body", 0.0f),
                new BoneNode("rightarm", "body", -5.0f),
                new BoneNode("rightItem", "rightarm", -5.0f));

        // Without weight probe (null -> BoneWeightProbe.NONE)
        SkeletonBinding unweighted = SkeletonBinding.resolve(nodes, null);

        // SKIP
        SkeletonBinding.Resolution skipped = unweighted.resolveTarget(BoneSemantic.RIGHT_FOREARM, MissingBonePolicy.SKIP);
        assertFalse(skipped.isResolved());
        assertNull(skipped.targetBone());
        assertEquals(MissingBonePolicy.SKIP, skipped.appliedPolicy());
        assertFalse(skipped.keepBindPose());
        assertTrue(skipped.originLine().contains("SKIP"));

        // FALLBACK_ANCESTOR: RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM
        SkeletonBinding.Resolution ancestor = unweighted.resolveTarget(
                BoneSemantic.RIGHT_HAND_LOCATOR, MissingBonePolicy.FALLBACK_ANCESTOR);
        assertTrue(ancestor.isResolved());
        assertEquals("rightarm", ancestor.targetBone());
        assertEquals(BoneSemantic.RIGHT_UPPER_ARM, ancestor.resolvedSemantic());
        assertEquals(MissingBonePolicy.FALLBACK_ANCESTOR, ancestor.appliedPolicy());
        assertFalse(ancestor.mirrored());
        assertTrue(ancestor.originLine().contains("RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM"));

        // FALLBACK_CHILD: RIGHT_HAND_LOCATOR -> RIGHT_ITEM
        SkeletonBinding.Resolution child = unweighted.resolveTarget(
                BoneSemantic.RIGHT_HAND_LOCATOR, MissingBonePolicy.FALLBACK_CHILD);
        assertTrue(child.isResolved());
        assertEquals("rightItem", child.targetBone());
        assertEquals(BoneSemantic.RIGHT_ITEM, child.resolvedSemantic());
        assertEquals(MissingBonePolicy.FALLBACK_CHILD, child.appliedPolicy());

        // MIRRORED_COUNTERPART: missing LEFT_UPPER_ARM -> RIGHT_UPPER_ARM with mirrored=true
        SkeletonBinding.Resolution mirrored = unweighted.resolveTarget(
                BoneSemantic.LEFT_UPPER_ARM, MissingBonePolicy.MIRRORED_COUNTERPART);
        assertTrue(mirrored.isResolved());
        assertEquals("rightarm", mirrored.targetBone());
        assertEquals(BoneSemantic.RIGHT_UPPER_ARM, mirrored.resolvedSemantic());
        assertTrue(mirrored.mirrored());
        assertEquals(MissingBonePolicy.MIRRORED_COUNTERPART, mirrored.appliedPolicy());

        // Midline bone has no mirrored counterpart
        SkeletonBinding.Resolution midlineMirror = unweighted.resolveTarget(
                BoneSemantic.WAIST, MissingBonePolicy.MIRRORED_COUNTERPART);
        assertFalse(midlineMirror.isResolved());
        assertNull(midlineMirror.targetBone());

        // KEEP_BIND_IF_WEIGHTED with null probe -> unweighted -> skip, keepBindPose=false
        SkeletonBinding.Resolution noProbe = unweighted.resolveTarget(
                BoneSemantic.RIGHT_FOREARM, MissingBonePolicy.KEEP_BIND_IF_WEIGHTED);
        assertFalse(noProbe.isResolved());
        assertFalse(noProbe.keepBindPose());
        assertNull(noProbe.targetBone());

        // KEEP_BIND_IF_WEIGHTED with mock BoneWeightProbe reporting rightarm weighted
        BoneWeightProbe mockProbe = boneName -> "rightarm".equals(boneName);
        SkeletonBinding weighted = SkeletonBinding.resolve(nodes, mockProbe);
        SkeletonBinding.Resolution keepBind = weighted.resolveTarget(
                BoneSemantic.RIGHT_FOREARM, MissingBonePolicy.KEEP_BIND_IF_WEIGHTED);
        assertFalse(keepBind.isResolved(), "keepBindPose must suppress track retargeting");
        assertTrue(keepBind.keepBindPose());
        assertEquals("rightarm", keepBind.targetBone());
        assertEquals(BoneSemantic.RIGHT_UPPER_ARM, keepBind.resolvedSemantic());
        assertEquals(MissingBonePolicy.KEEP_BIND_IF_WEIGHTED, keepBind.appliedPolicy());
        assertTrue(keepBind.originLine().contains("KEEP_BIND_IF_WEIGHTED"));
        assertTrue(keepBind.originLine().contains("rightarm"));
    }

    @Test
    void locatorFallbackChainStopsAtUpperArm() {
        // Skeleton with only body & head (no arm bones)
        SkeletonBinding torsoOnly = SkeletonBinding.resolve(List.of(
                new BoneNode("body", 0.0f),
                new BoneNode("head", "body", 0.0f)));
        SkeletonBinding.Resolution res = torsoOnly.resolveLocator(BoneSemantic.RIGHT_HAND_LOCATOR);
        assertFalse(res.isResolved(), "Locator fallback must not jump onto torso/body");
        assertNull(res.targetBone());
        assertTrue(res.originLine().contains("RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM"));
    }

    // ---- 7. pillager.banner skeleton fixture + core Skeleton adapter ----

    @Test
    void pillagerBannerSkeletonFixtureResolvesSemanticsSidesAndLocatorChain() {
        // Fixture: root/waist/body/head/nose/banner/leftLeg/rightLeg/rightarm/rightItem/leftarm
        // Mirrored pivots matching real pillager.banner.geo-2.fixed.bbmodel (+X rightarm, -X leftarm)
        List<String> names = List.of(
                "root", "waist", "body", "head", "nose", "banner",
                "leftLeg", "rightLeg", "rightarm", "rightItem", "leftarm");
        int[] parents = {
                -1, // 0 root
                0,  // 1 waist
                1,  // 2 body
                2,  // 3 head
                3,  // 4 nose
                3,  // 5 banner
                1,  // 6 leftLeg
                1,  // 7 rightLeg
                2,  // 8 rightarm
                8,  // 9 rightItem
                2   // 10 leftarm
        };
        float[] pivots = {
                0f, 0f, 0f,    // root
                0f, 12f, 0f,   // waist
                0f, 12f, 0f,   // body
                0f, 24f, 0f,   // head
                0f, 26f, -2f,  // nose
                0f, 32f, 0f,   // banner
                -2f, 12f, 0f,  // leftLeg (-X -> mirrored!)
                2f, 12f, 0f,   // rightLeg (+X -> mirrored!)
                5f, 22f, 0f,   // rightarm (+X -> mirrored!)
                5f, 12f, -2f,  // rightItem (+X -> mirrored!)
                -5f, 22f, 0f   // leftarm (-X -> mirrored!)
        };
        Skeleton coreSkeleton = new Skeleton(names, parents, pivots);
        SkeletonBinding binding = SkeletonBinding.resolve(coreSkeleton);

        assertEquals("root", binding.targetOf(BoneSemantic.ROOT));
        assertEquals("waist", binding.targetOf(BoneSemantic.WAIST));
        assertEquals("body", binding.targetOf(BoneSemantic.BODY));
        assertEquals("head", binding.targetOf(BoneSemantic.HEAD));
        assertEquals("leftLeg", binding.targetOf(BoneSemantic.LEFT_UPPER_LEG));
        assertEquals("rightLeg", binding.targetOf(BoneSemantic.RIGHT_UPPER_LEG));
        assertEquals("rightarm", binding.targetOf(BoneSemantic.RIGHT_UPPER_ARM));
        assertEquals("rightItem", binding.targetOf(BoneSemantic.RIGHT_ITEM));
        assertEquals("leftarm", binding.targetOf(BoneSemantic.LEFT_UPPER_ARM));
        assertNull(binding.targetOf(BoneSemantic.RIGHT_HAND_LOCATOR));
        assertNull(binding.targetOf(BoneSemantic.RIGHT_FOREARM));

        // Sides & preset mirror detection
        assertEquals(1.0f, binding.sideOf("rightarm"));
        assertEquals(-1.0f, binding.sideOf("leftarm"));
        assertEquals(1.0f, binding.sideOf("rightLeg"));
        assertEquals(-1.0f, binding.sideOf("leftLeg"));
        assertEquals(0.0f, binding.sideOf("body"));

        assertTrue(binding.mirrorsPresetBone("RightArm", "rightarm"));
        assertTrue(binding.mirrorsPresetBone("LeftArm", "leftarm"));
        assertTrue(binding.mirrorsPresetBone("LeftLeg", "leftLeg"));
        assertTrue(binding.mirrorsPresetBone("RightLeg", "rightLeg"));
        assertFalse(binding.mirrorsPresetBone("Body", "body"));
        assertFalse(binding.mirrorsPresetBone("Head", "head"));

        // Locator fallback chain on pillager.banner:
        // RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM => rightarm
        SkeletonBinding.Resolution locator = binding.resolveLocator(BoneSemantic.RIGHT_HAND_LOCATOR);
        assertNotNull(locator);
        assertTrue(locator.isResolved());
        assertEquals("rightarm", locator.targetBone());
        assertEquals(BoneSemantic.RIGHT_UPPER_ARM, locator.resolvedSemantic());
        assertTrue(locator.originLine().contains("RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM => rightarm"));

        // Direct item resolution picks rightItem
        SkeletonBinding.Resolution item = binding.resolveLocator(BoneSemantic.RIGHT_ITEM);
        assertTrue(item.isResolved());
        assertTrue(item.directMatch());
        assertEquals("rightItem", item.targetBone());
    }
}
