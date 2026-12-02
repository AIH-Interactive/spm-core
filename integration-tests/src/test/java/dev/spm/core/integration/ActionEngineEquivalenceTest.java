package dev.spm.core.integration;

import dev.spm.core.action.wire.ActionStateWire;
import dev.spm.core.api.FormatHint;
import dev.spm.core.api.ModelSourceKind;
import dev.spm.core.api.Skeleton;
import dev.spm.core.api.action.ActionAvailabilityReport;
import dev.spm.core.api.action.ActionBindingTable;
import dev.spm.core.api.action.ActionCatalog;
import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionDescriptor;
import dev.spm.core.api.action.ActionFormatKind;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionPerspective;
import dev.spm.core.api.action.ActionResolutionSource;
import dev.spm.core.api.action.ActionResolver;
import dev.spm.core.api.action.EngineActionLibrary;
import dev.spm.core.api.action.FormatBinder;
import dev.spm.core.api.action.ModelClipInventory;
import dev.spm.core.api.action.ResolvedClipName;
import dev.spm.core.api.skeleton.BoneAliasTable;
import dev.spm.core.api.skeleton.BoneNode;
import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.skeleton.BoneWeightProbe;
import dev.spm.core.api.skeleton.MissingBonePolicy;
import dev.spm.core.api.skeleton.SkeletonBinding;
import dev.spm.core.scene.AnimationClip;
import dev.spm.core.scene.AnimationSampler;
import dev.spm.core.scene.ClipOps;
import dev.spm.core.scene.EulerConventions;
import dev.spm.core.scene.FixedStepClock;
import dev.spm.core.scene.KeyframeCurve;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end equivalence and isolation gate for the spm-core 1.3.8 action &amp; skeleton engine:
 * {@link ActionCatalog} + {@link FormatBinder} (YSM / BBMODEL / FIGURA) + {@link ActionResolver} +
 * {@link SkeletonBinding} + {@link ClipOps} + {@link EulerConventions} + {@link ActionStateWire} +
 * strict source/bytecode host-isolation checks across {@code api} and {@code scene}.
 */
class ActionEngineEquivalenceTest {

    private static final Pattern API_ALLOWED_IMPORT =
            Pattern.compile("^import\\s+(?:java\\.|dev\\.spm\\.core\\.api\\.)[A-Za-z0-9_.*]+;$");
    private static final Pattern SCENE_ALLOWED_IMPORT =
            Pattern.compile("^import\\s+(?:static\\s+)?(?:java\\.|dev\\.spm\\.core\\.api\\.|dev\\.spm\\.core\\.scene\\.)[A-Za-z0-9_.*]+;$");

    private static final String[] FORBIDDEN_SOURCE_TOKENS = {
            "net." + "minecraft",
            "net/" + "minecraft",
            "net." + "fabricmc",
            "net." + "neoforged",
            "com." + "micaftic"
    };

    private static final String[] FORBIDDEN_CONSTANT_POOL_TOKENS = {
            "net/" + "minecraft/",
            "net/" + "fabricmc/",
            "net/" + "neoforged/",
            "com/" + "micaftic/",
            "com/google/gson/",
            "org/joml/",
            "io/netty/",
            "org/lwjgl/"
    };

    @Test
    void crossFormatBindersAndResolverConvergeOnSingleSemanticVocabulary() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();

        assertEquals(ActionFormatKind.YSM, ActionFormatKind.of(ModelSourceKind.YSM_MANIFEST).orElseThrow());
        assertEquals(ActionFormatKind.YSM, ActionFormatKind.of(FormatHint.YSM_PAYLOAD).orElseThrow());
        assertEquals(ActionFormatKind.BBMODEL, ActionFormatKind.of(ModelSourceKind.BBMODEL_PROJECT).orElseThrow());
        assertEquals(ActionFormatKind.BBMODEL, ActionFormatKind.of(FormatHint.BEDROCK).orElseThrow());
        assertEquals(ActionFormatKind.FIGURA, ActionFormatKind.of(ModelSourceKind.FIGURA_AVATAR).orElseThrow());
        assertEquals(ActionFormatKind.FIGURA, ActionFormatKind.of(FormatHint.FIGURA).orElseThrow());

        // Engine library mimicking BuiltinBbmodelActionPreset / BuiltinDefaultActionPreset:
        // note that in BBMODEL engine presets "extra0" is Wave and "extra1" is Sit,
        // whereas in a YSM pack "extra0" might be sit and "extra1" explicitly bound to Wave!
        EngineActionLibrary engineLibrary = EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.idle"), "builtin.idle")
                .thirdPerson(ActionId.of("action.fly"), "builtin.fly")
                .thirdPerson(ActionId.of("action.wave"), "extra0")
                .thirdPerson(ActionId.of("action.sit_emote"), "extra1")
                .thirdPerson(ActionId.of("action.cheer"), "extra2")
                .thirdPerson(ActionId.of("action.point"), "extra3")
                .thirdPerson(ActionId.of("action.item_use:generic"), "builtin.use_mainhand")
                .firstPerson(ActionId.of("action.first_person:arm_sway"), "fp.arm_sway")
                .build();

        ActionResolver resolver = new ActionResolver(catalog, engineLibrary);

        // 1. YSM model: extra0..extra25 present; author explicitly binds action.wave -> extra1
        Set<String> ysmClips = new LinkedHashSet<>();
        ysmClips.add("idle");
        ysmClips.add("climb");
        ysmClips.add("sit");
        ysmClips.add("lance_charge");
        ysmClips.add("hold_mainhand:sword$minecraft:diamond_sword");
        for (int i = 0; i < 26; i++) {
            ysmClips.add("extra" + i);
        }
        ActionBindingTable ysmBindings = FormatBinder.forFormat(ActionFormatKind.YSM).bind(
                catalog,
                ModelClipInventory.of(ysmClips, Set.of("idle", "hold_mainhand:sword")),
                Map.of(ActionId.of("action.wave"), "extra1"),
                Map.of());

        // 2. BBMODEL: 0 model animations (even if rogue YSM-named clip strings exist in inventory, convention is NOT guessed)
        ActionBindingTable bbmodelBindings = FormatBinder.forFormat(ActionFormatKind.BBMODEL).bind(
                catalog,
                ModelClipInventory.ofThirdPerson(Set.of("hold_mainhand:sword")));

        // 3. FIGURA: never participates in ActionId -> clip binding even if explicit/inventory clips are supplied
        ActionBindingTable figuraBindings = FormatBinder.forFormat(ActionFormatKind.FIGURA).bind(
                catalog,
                ModelClipInventory.of(Set.of("idle", "lua_arbitrary_clip"), Set.of("fp_lua")),
                Map.of(ActionId.of("action.wave"), "lua_arbitrary_clip"),
                Map.of());

        ActionId wave = ActionId.of("action.wave");
        ResolvedClipName ysmWave = resolver.resolveThirdPerson(wave, ActionFormatKind.YSM, ysmBindings);
        ResolvedClipName bbWave = resolver.resolveThirdPerson(wave, ActionFormatKind.BBMODEL, bbmodelBindings);
        ResolvedClipName figWave = resolver.resolveThirdPerson(wave, ActionFormatKind.FIGURA, figuraBindings);

        // Iron law (§2.4): one semantic ActionId ("action.wave") resolves cleanly to "extra1" on YSM (MODEL)
        // and "extra0" on BBMODEL/FIGURA (ENGINE_LIBRARY), with zero format-specific branching in the resolver.
        assertEquals(ActionResolutionSource.MODEL, ysmWave.source());
        assertEquals("extra1", ysmWave.clipName());
        assertEquals(ActionResolutionSource.ENGINE_LIBRARY, bbWave.source());
        assertEquals("extra0", bbWave.clipName());
        assertEquals(ActionResolutionSource.ENGINE_LIBRARY, figWave.source());
        assertEquals("extra0", figWave.clipName());

        // YSM regex tag matching & multi-step fallback chains within Tier 1 (MODEL)
        ResolvedClipName ysmSword = resolver.resolveThirdPerson(
                ActionId.of("action.item_hold:sword"), ActionFormatKind.YSM, ysmBindings);
        assertEquals(ActionResolutionSource.MODEL, ysmSword.source());
        assertEquals("hold_mainhand:sword$minecraft:diamond_sword", ysmSword.clipName());

        ResolvedClipName ysmLanceRideCharge = resolver.resolveThirdPerson(
                ActionId.of("action.lance_ride_charge"), ActionFormatKind.YSM, ysmBindings);
        assertEquals(ActionResolutionSource.MODEL, ysmLanceRideCharge.source());
        assertEquals("lance_charge", ysmLanceRideCharge.clipName());
        assertEquals(List.of("model:action.lance_ride_charge", "model:action.lance_charge"),
                ysmLanceRideCharge.fallbackPath());

        ResolvedClipName ysmLadderDown = resolver.resolveThirdPerson(
                ActionId.of("action.ladder_down"), ActionFormatKind.YSM, ysmBindings);
        assertEquals(ActionResolutionSource.MODEL, ysmLadderDown.source());
        assertEquals("climb", ysmLadderDown.clipName());

        ResolvedClipName ysmRidePig = resolver.resolveThirdPerson(
                ActionId.of("action.ride_pig"), ActionFormatKind.YSM, ysmBindings);
        assertEquals(ActionResolutionSource.MODEL, ysmRidePig.source());
        assertEquals("sit", ysmRidePig.clipName());

        // BBMODEL fallback chain in Tier 2 (ENGINE_LIBRARY) & Tier 3 (VANILLA_HUMANOID)
        ResolvedClipName bbLanceRideCharge = resolver.resolveThirdPerson(
                ActionId.of("action.lance_ride_charge"), ActionFormatKind.BBMODEL, bbmodelBindings);
        assertEquals(ActionResolutionSource.ENGINE_LIBRARY, bbLanceRideCharge.source());
        assertEquals("builtin.use_mainhand", bbLanceRideCharge.clipName());

        ResolvedClipName bbWalk = resolver.resolveThirdPerson(
                ActionId.of("action.walk"), ActionFormatKind.BBMODEL, bbmodelBindings);
        assertEquals(ActionResolutionSource.VANILLA_HUMANOID, bbWalk.source());
        assertNull(bbWalk.clipName());

        // Availability reports confirm 100% required coverage on all 3 formats and zero MODEL hits on BBMODEL/FIGURA
        ActionAvailabilityReport ysmReport = resolver.inspect(
                "ysm_hero", ActionFormatKind.YSM, ysmBindings, ActionPerspective.THIRD_PERSON);
        ActionAvailabilityReport bbReport = resolver.inspect(
                "pillager_banner", ActionFormatKind.BBMODEL, bbmodelBindings, ActionPerspective.THIRD_PERSON);
        ActionAvailabilityReport figReport = resolver.inspect(
                "figura_avatar", ActionFormatKind.FIGURA, figuraBindings, ActionPerspective.THIRD_PERSON);

        assertTrue(ysmReport.allRequiredAvailable(), () -> "YSM missing: " + ysmReport.missingRequired());
        assertTrue(bbReport.allRequiredAvailable(), () -> "BBMODEL missing: " + bbReport.missingRequired());
        assertTrue(figReport.allRequiredAvailable(), () -> "FIGURA missing: " + figReport.missingRequired());
        assertEquals(0, bbReport.bySource(ActionResolutionSource.MODEL).size());
        assertEquals(0, figReport.bySource(ActionResolutionSource.MODEL).size());
    }

    @Test
    void endToEndPillagerBannerRetargetMirrorEulerAndWirePipeline() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();

        // Descriptor invariant (§2.1 & §9.5): duration/keyframes NEVER enter ActionDescriptor
        for (RecordComponent component : ActionDescriptor.class.getRecordComponents()) {
            String field = component.getName().toLowerCase(java.util.Locale.ROOT);
            assertFalse(field.contains("duration") || field.contains("length") || field.contains("keyframe"),
                    "ActionDescriptor must never carry clip duration or keyframes: " + component.getName());
        }

        EngineActionLibrary bbLibrary = EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.wave"), "extra0")
                .thirdPerson(ActionId.of("action.fly"), "fly")
                .build();
        ActionResolver resolver = new ActionResolver(catalog, bbLibrary);
        ActionBindingTable bbBindings = FormatBinder.forFormat(ActionFormatKind.BBMODEL)
                .bind(catalog, ModelClipInventory.empty());

        ActionId waveId = ActionId.of("action.wave");
        ActionId flyId = ActionId.of("action.fly");
        ResolvedClipName waveResolved = resolver.resolveThirdPerson(waveId, ActionFormatKind.BBMODEL, bbBindings);
        ResolvedClipName flyResolved = resolver.resolveThirdPerson(flyId, ActionFormatKind.BBMODEL, bbBindings);
        assertEquals("extra0", waveResolved.clipName());
        assertEquals("fly", flyResolved.clipName());

        // FixedStepClock + ActionStateWire round-trip (7B core, 11B player frame, 16B tagged frame)
        FixedStepClock clock = new FixedStepClock(60);
        clock.advance(1_000_000_000L);
        FixedStepClock.Advance tick = clock.advance(1_500_000_000L); // +0.5s at 60Hz = 30 steps
        assertEquals(30L, tick.totalSteps());

        int waveOrdinal = catalog.ordinal(waveId);
        byte wireFlags = (byte) (ActionStateWire.FLAG_ACTIVE | ActionStateWire.FLAG_LOOPING);
        ActionStateWire.PlayerFrame outbound = ActionStateWire.PlayerFrame.of(
                77, waveOrdinal, wireFlags, (int) tick.totalSteps());

        ByteBuffer wireBuf = ByteBuffer.allocate(ActionStateWire.CORE_WIRE_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        ActionStateWire.encodeCore(outbound.toCoreState(), wireBuf);
        assertEquals(ByteOrder.LITTLE_ENDIAN, wireBuf.order());
        wireBuf.flip();
        ActionStateWire.CoreState decodedCore = ActionStateWire.decodeCore(wireBuf);
        assertEquals(waveOrdinal, decodedCore.actionOrdinal());
        assertTrue(decodedCore.isActive());
        assertFalse(decodedCore.isFirstPerson());

        byte[] playerBytes = ActionStateWire.encodePlayerFrame(outbound);
        byte[] taggedBytes = ActionStateWire.encodeTaggedFrame(outbound);
        assertEquals(ActionStateWire.PLAYER_FRAME_BYTES, playerBytes.length);
        assertEquals(ActionStateWire.TAGGED_FRAME_BYTES, taggedBytes.length);
        ActionStateWire.PlayerFrame decodedTagged = ActionStateWire.decodeTaggedFrame(taggedBytes);
        assertEquals(outbound, decodedTagged);

        ActionDescriptor recoveredDescriptor = catalog.byOrdinal(decodedTagged.actionOrdinal()).orElseThrow();
        assertEquals(waveId, recoveredDescriptor.id());
        assertEquals(ActionChannel.EMOTE, recoveredDescriptor.channel());
        assertTrue(recoveredDescriptor.bones().contains(BoneSemantic.RIGHT_UPPER_ARM));
        ActionStateWire.validateAppendOnly(catalog.idKeys(), catalog);

        // Standard humanoid skeleton (-X right, +X left) vs mirrored pillager.banner skeleton (+X right, -X left)
        Skeleton vanillaSkeleton = new Skeleton(
                List.of("root", "body", "head", "RightArm", "LeftArm", "LeftLeg", "RightLeg"),
                new int[]{-1, 0, 1, 1, 1, 0, 0},
                new float[]{
                        0f, 0f, 0f,
                        0f, 12f, 0f,
                        0f, 24f, 0f,
                        -5f, 22f, 0f,
                        5f, 22f, 0f,
                        2f, 12f, 0f,
                        -2f, 12f, 0f
                });
        Skeleton pillagerSkeleton = new Skeleton(
                List.of("root", "waist", "body", "head", "nose", "banner",
                        "leftLeg", "rightLeg", "rightarm", "rightItem", "leftarm"),
                new int[]{-1, 0, 1, 2, 3, 3, 1, 1, 2, 8, 2},
                new float[]{
                        0f, 0f, 0f,
                        0f, 12f, 0f,
                        0f, 12f, 0f,
                        0f, 24f, 0f,
                        0f, 26f, -2f,
                        0f, 32f, 0f,
                        -2f, 12f, 0f,
                        2f, 12f, 0f,
                        5f, 22f, 0f,
                        5f, 12f, -2f,
                        -5f, 22f, 0f
                });

        SkeletonBinding vanillaBinding = SkeletonBinding.resolve(vanillaSkeleton);
        SkeletonBinding pillagerBinding = SkeletonBinding.resolve(pillagerSkeleton);

        // Locator & held-item chain verification on pillager.banner
        SkeletonBinding.Resolution locatorRes = pillagerBinding.resolveLocator(BoneSemantic.RIGHT_HAND_LOCATOR);
        assertTrue(locatorRes.isResolved());
        assertEquals("rightarm", locatorRes.targetBone());
        assertTrue(locatorRes.originLine().contains("RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM => rightarm"));
        assertEquals("rightItem", pillagerBinding.resolveLocator(BoneSemantic.RIGHT_ITEM).targetBone());

        // Authoring preset clips ("extra0" Wave + "fly") as both AnimationClip and TrackClip (with Molang)
        Map<String, KeyframeCurve> waveCurves = new LinkedHashMap<>();
        waveCurves.put("RightArm.rotation.x", linearCurve(0.0, -140.0, 0.25, -140.0, 0.5, -140.0));
        waveCurves.put("RightArm.rotation.y", linearCurve(0.0, 0.0, 0.25, 10.0, 0.5, 0.0));
        waveCurves.put("RightArm.rotation.z", linearCurve(0.0, 0.0, 0.25, 25.0, 0.5, 0.0));
        waveCurves.put("RightArm.position.x", linearCurve(0.0, 0.0, 0.25, 2.0, 0.5, 0.0));
        AnimationClip waveClip = new AnimationClip(waveResolved.clipName(), 1.0, true, waveCurves, List.of());

        Map<String, KeyframeCurve> flyCurves = new LinkedHashMap<>();
        flyCurves.put("LeftLeg.rotation.x", linearCurve(0.0, 25.0, 0.5, 30.0, 1.0, 25.0));
        flyCurves.put("LeftLeg.rotation.z", linearCurve(0.0, 5.0, 0.5, 8.0, 1.0, 5.0));
        flyCurves.put("RightLeg.rotation.x", linearCurve(0.0, 25.0, 0.5, 30.0, 1.0, 25.0));
        flyCurves.put("RightLeg.rotation.z", linearCurve(0.0, -5.0, 0.5, -8.0, 1.0, -5.0));
        AnimationClip flyClip = new AnimationClip(flyResolved.clipName(), 1.0, true, flyCurves, List.of());

        AnimationClip vanillaWave = ClipOps.retarget(waveClip, vanillaBinding, MissingBonePolicy.FALLBACK_ANCESTOR);
        AnimationClip pillagerWave = ClipOps.retarget(waveClip, pillagerBinding, MissingBonePolicy.FALLBACK_ANCESTOR);
        AnimationClip pillagerFly = ClipOps.retarget(flyClip, pillagerBinding, MissingBonePolicy.FALLBACK_ANCESTOR);

        // Standard humanoid keeps authored signs; mirrored pillager flips rot Y/Z and pos X
        assertEquals(25.0, vanillaWave.curves().get("RightArm.rotation.z").sample(0.25), 1e-6);
        assertEquals(10.0, vanillaWave.curves().get("RightArm.rotation.y").sample(0.25), 1e-6);
        assertEquals(2.0, vanillaWave.curves().get("RightArm.position.x").sample(0.25), 1e-6);

        double mirroredX = pillagerWave.curves().get("rightarm.rotation.x").sample(0.25);
        double mirroredY = pillagerWave.curves().get("rightarm.rotation.y").sample(0.25);
        double mirroredZ = pillagerWave.curves().get("rightarm.rotation.z").sample(0.25);
        assertEquals(-140.0, mirroredX, 1e-6);
        assertEquals(-10.0, mirroredY, 1e-6);
        assertEquals(-25.0, mirroredZ, 1e-6);
        assertEquals(-2.0, pillagerWave.curves().get("rightarm.position.x").sample(0.25), 1e-6);

        // Fly legs splay outward instead of pigeon-toed inward on mirrored pillager
        assertEquals(-8.0, pillagerFly.curves().get("leftLeg.rotation.z").sample(0.5), 1e-6);
        assertEquals(8.0, pillagerFly.curves().get("rightLeg.rotation.z").sample(0.5), 1e-6);
        assertEquals(30.0, pillagerFly.curves().get("leftLeg.rotation.x").sample(0.5), 1e-6);

        // TrackClip retarget preserves Molang expressions untouched while mirroring numeric limbs
        ClipOps.TrackClip trackWave = new ClipOps.TrackClip("extra0", 1.0, true, List.of(
                new ClipOps.BoneTrack("RightArm",
                        List.of(new ClipOps.Keyframe(0.25, new Object[]{-140.0, 10.0, 25.0})),
                        List.of(new ClipOps.Keyframe(0.25, new Object[]{2.0, 3.0, 4.0})),
                        List.of(new ClipOps.Keyframe(0.25, new Object[]{1.25, 1.25, 1.25}))),
                new ClipOps.BoneTrack("Head",
                        List.of(new ClipOps.Keyframe(0.25, new Object[]{"math.sin(query.anim_time*180)*5", 0.0, 12.0})),
                        List.of(),
                        List.of())));
        ClipOps.TrackClip retargetedTrack = ClipOps.retarget(trackWave, pillagerBinding, MissingBonePolicy.FALLBACK_ANCESTOR);
        assertEquals(-25.0, ((Number) retargetedTrack.bone("rightarm").rotation().get(0).post()[2]).doubleValue(), 1e-6);
        assertEquals("math.sin(query.anim_time*180)*5", retargetedTrack.bone("head").rotation().get(0).post()[0]);
        assertEquals(12.0, ((Number) retargetedTrack.bone("head").rotation().get(0).post()[2]).doubleValue(), 1e-6);

        // Sampled Euler -> EulerConventions.toHostStorageDegrees -> 3x3 rotation matrix equivalence
        float[] hostDeg = EulerConventions.toHostStorageDegrees((float) mirroredX, (float) mirroredY, (float) mirroredZ);
        double[] coreRad = AnimationSampler.fromConvention(
                new double[]{mirroredX, mirroredY, mirroredZ},
                AnimationSampler.AxisConvention.POSITIVE_DEGREES);
        double[] hostRad = AnimationSampler.fromConvention(
                new double[]{hostDeg[0], hostDeg[1], hostDeg[2]},
                EulerConventions.Convention.HOST_STORAGE.axisConvention());
        double[] coreMatrix = AnimationSampler.toMatrix(coreRad, AnimationSampler.EulerOrder.ZYX);
        double[] hostMatrix = AnimationSampler.toMatrix(hostRad, AnimationSampler.EulerOrder.XYZ);
        assertArrayEquals(coreMatrix, hostMatrix, 1e-5);
    }

    @Test
    void firstPersonIsolationAndWeightedSkinPolicyEndToEnd() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        ActionId fpEquip = ActionId.of("action.first_person:item_equip");
        ActionId holdLance = ActionId.of("action.lance_hold");

        ActionBindingTable ysmBindings = FormatBinder.forFormat(ActionFormatKind.YSM).bind(
                catalog,
                ModelClipInventory.of(Set.of("lance_stand"), Set.of("item_equip", "fp_lance_stand")),
                Map.of(),
                Map.of(holdLance, "fp_lance_stand"));
        ActionResolver resolver = new ActionResolver(catalog, EngineActionLibrary.empty());

        assertEquals(ActionResolutionSource.UNAVAILABLE,
                resolver.resolveThirdPerson(fpEquip, ActionFormatKind.YSM, ysmBindings).source());
        assertEquals("item_equip",
                resolver.resolveFirstPerson(fpEquip, ActionFormatKind.YSM, ysmBindings).clipName());
        assertEquals("lance_stand",
                resolver.resolveThirdPerson(holdLance, ActionFormatKind.YSM, ysmBindings).clipName());
        assertEquals("fp_lance_stand",
                resolver.resolveFirstPerson(holdLance, ActionFormatKind.YSM, ysmBindings).clipName());

        // First-person weapon arm alias normalization
        assertEquals("RightHandLocator", BoneAliasTable.firstPersonArmTarget("rightItem"));
        assertEquals("RightArm", BoneAliasTable.firstPersonArmTarget("right_bicep"));
        assertEquals("LeftForeArm", BoneAliasTable.firstPersonArmTarget("leftLowerArm"));

        // KEEP_BIND_IF_WEIGHTED vs FALLBACK_ANCESTOR vs MIRRORED_COUNTERPART in ClipOps.retarget
        List<BoneNode> partialArmRig = List.of(
                new BoneNode("root", null, 0.0f),
                new BoneNode("body", "root", 0.0f),
                new BoneNode("rightarm", "body", -5.0f));
        BoneWeightProbe weightedArmProbe = "rightarm"::equals;
        SkeletonBinding weightedBinding = SkeletonBinding.resolve(partialArmRig, weightedArmProbe);

        AnimationClip forearmAndLeftClip = new AnimationClip("test_clip", 1.0, false, Map.of(
                "RightForeArm.rotation.z", linearCurve(0.0, 0.0, 0.5, 20.0, 1.0, 20.0),
                "LeftArm.rotation.z", linearCurve(0.0, 0.0, 0.5, 15.0, 1.0, 15.0)), List.of());

        AnimationClip keepBindResult = ClipOps.retarget(
                forearmAndLeftClip, weightedBinding, MissingBonePolicy.KEEP_BIND_IF_WEIGHTED);
        assertTrue(keepBindResult.curves().isEmpty(),
                "KEEP_BIND_IF_WEIGHTED must preserve weighted ancestor in bind pose instead of overwriting it");

        AnimationClip mirroredCounterpartResult = ClipOps.retarget(
                forearmAndLeftClip, weightedBinding, MissingBonePolicy.MIRRORED_COUNTERPART);
        assertEquals(-15.0, mirroredCounterpartResult.curves().get("rightarm.rotation.z").sample(0.5), 1e-6);
    }

    @Test
    void apiAndSceneSourcesAndBytecodeHaveStrictImportWhitelistAndZeroHostDependencies() throws Exception {
        Path repoRoot = locateRepoRoot();
        Path apiMain = repoRoot.resolve("api/src/main/java");
        Path sceneMain = repoRoot.resolve("scene/src/main/java");
        assertTrue(Files.isDirectory(apiMain), "Missing api/src/main/java under " + repoRoot);
        assertTrue(Files.isDirectory(sceneMain), "Missing scene/src/main/java under " + repoRoot);

        int apiCount = assertSourceImports(apiMain, API_ALLOWED_IMPORT, "api/src/main/java");
        int sceneCount = assertSourceImports(sceneMain, SCENE_ALLOWED_IMPORT, "scene/src/main/java");
        assertTrue(apiCount >= 50, "Expected >= 50 Java sources in api/src/main/java, found " + apiCount);
        assertTrue(sceneCount >= 50, "Expected >= 50 Java sources in scene/src/main/java, found " + sceneCount);

        // Scan every Java source across all modules (<module>/src/**):
        // - zero forbidden imports in ANY main or test file across the entire repo
        // - zero forbidden host/Minecraft tokens anywhere in ANY product main source (*/src/main/java/**)
        int totalJavaFiles = 0;
        int mainJavaFiles = 0;
        List<String> violations = new ArrayList<>();
        List<Path> moduleSrcDirs;
        try (Stream<Path> top = Files.list(repoRoot)) {
            moduleSrcDirs = top
                    .filter(Files::isDirectory)
                    .filter(p -> !isIgnoredBuildPath(repoRoot.relativize(p)))
                    .map(p -> p.resolve("src"))
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList();
        }
        for (Path srcDir : moduleSrcDirs) {
            try (Stream<Path> walk = Files.walk(srcDir)) {
                List<Path> moduleJava = walk
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".java"))
                        .sorted()
                        .toList();
                for (Path file : moduleJava) {
                    totalJavaFiles++;
                    String rel = repoRoot.relativize(file).toString().replace('\\', '/');
                    boolean isMainSource = rel.contains("/src/main/");
                    if (isMainSource) {
                        mainJavaFiles++;
                    }
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        String trimmed = line.trim();
                        if (trimmed.startsWith("import ") || isMainSource) {
                            for (String forbidden : FORBIDDEN_SOURCE_TOKENS) {
                                if (line.contains(forbidden)) {
                                    violations.add(rel + ":" + (i + 1) + " contains forbidden host reference '" + forbidden + "'");
                                }
                            }
                        }
                    }
                }
            }
        }
        assertTrue(totalJavaFiles >= 300, "Expected >= 300 Java files across spm-core, scanned " + totalJavaFiles);
        assertTrue(mainJavaFiles >= 200, "Expected >= 200 product main Java files across spm-core, scanned " + mainJavaFiles);
        assertEquals(List.of(), violations, "Host/Minecraft reference violations found");

        // Bytecode constant-pool & Java 17 (major=61) verification on compiled api and scene classes
        int apiClasses = inspectCodeSourceBytecode(ActionCatalog.class);
        int sceneClasses = inspectCodeSourceBytecode(ClipOps.class);
        assertTrue(apiClasses >= 50, "Expected >= 50 compiled classes in api, inspected " + apiClasses);
        assertTrue(sceneClasses >= 50, "Expected >= 50 compiled classes in scene, inspected " + sceneClasses);
    }

    private static int assertSourceImports(Path sourceRoot, Pattern whitelist, String label) throws IOException {
        List<String> violations = new ArrayList<>();
        int filesScanned = 0;
        try (Stream<Path> walk = Files.walk(sourceRoot)) {
            List<Path> files = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .toList();
            for (Path file : files) {
                filesScanned++;
                String rel = sourceRoot.relativize(file).toString().replace('\\', '/');
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String trimmed = lines.get(i).trim();
                    if (trimmed.startsWith("import ")) {
                        if (!whitelist.matcher(trimmed).matches()) {
                            violations.add(label + "/" + rel + ":" + (i + 1) + " disallowed import: " + trimmed);
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), violations, "Disallowed imports in " + label);
        return filesScanned;
    }

    private static int inspectCodeSourceBytecode(Class<?> anchor) throws Exception {
        Path location = Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
        int count = 0;
        if (Files.isRegularFile(location)) {
            try (JarFile jar = new JarFile(location.toFile())) {
                var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    if (!entry.getName().endsWith(".class")) {
                        continue;
                    }
                    try (InputStream in = jar.getInputStream(entry)) {
                        verifyClassBytes(location.getFileName() + "!" + entry.getName(), in.readAllBytes());
                    }
                    count++;
                }
            }
        } else {
            try (Stream<Path> walk = Files.walk(location)) {
                List<Path> classes = walk
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".class"))
                        .sorted()
                        .toList();
                for (Path cls : classes) {
                    verifyClassBytes(location.relativize(cls).toString(), Files.readAllBytes(cls));
                    count++;
                }
            }
        }
        return count;
    }

    private static void verifyClassBytes(String label, byte[] bytes) {
        assertTrue(bytes.length >= 8, label + ": truncated classfile");
        int magic = ((bytes[0] & 0xFF) << 24)
                | ((bytes[1] & 0xFF) << 16)
                | ((bytes[2] & 0xFF) << 8)
                | (bytes[3] & 0xFF);
        int major = ((bytes[6] & 0xFF) << 8) | (bytes[7] & 0xFF);
        assertEquals(0xCAFEBABE, magic, label + ": invalid classfile magic");
        assertEquals(61, major, label + ": classfile must be Java 17 (major 61)");

        String latin1 = new String(bytes, StandardCharsets.ISO_8859_1);
        for (String forbidden : FORBIDDEN_CONSTANT_POOL_TOKENS) {
            assertFalse(latin1.contains(forbidden), label + ": constant pool references forbidden " + forbidden);
        }
    }

    private static Path locateRepoRoot() {
        Path cur = Path.of("").toAbsolutePath();
        while (cur != null) {
            if (Files.isRegularFile(cur.resolve("settings.gradle"))
                    && Files.isDirectory(cur.resolve("api/src/main/java"))
                    && Files.isDirectory(cur.resolve("scene/src/main/java"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        throw new IllegalStateException("Could not locate spm-core repository root from " + Path.of("").toAbsolutePath());
    }

    private static boolean isIgnoredBuildPath(Path relative) {
        for (Path part : relative) {
            String name = part.toString();
            if (".git".equals(name) || ".gradle".equals(name) || "build".equals(name) || "target".equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static KeyframeCurve linearCurve(
            double t0, double v0,
            double t1, double v1,
            double t2, double v2) {
        return new KeyframeCurve(
                List.of(
                        new KeyframeCurve.Key(t0, v0),
                        new KeyframeCurve.Key(t1, v1),
                        new KeyframeCurve.Key(t2, v2)),
                KeyframeCurve.Interpolation.LINEAR);
    }
}
