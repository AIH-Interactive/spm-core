package dev.spm.core.format.bbmodel;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonBoolean;
import dev.spm.core.api.ModelDocument.JsonNumber;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.scene.AnimationSampler;
import dev.spm.core.scene.EulerConventions;
import dev.spm.core.scene.PoseAnimationLibrary;
import dev.spm.core.scene.PoseAnimationPlayer;
import dev.spm.core.scene.SceneInputs;
import dev.spm.core.scene.ScriptBudget;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * C6 core-side acceptance: the runtime source publishes the same Core pose the library and coded
 * sampler evaluate, keeps render units with no inverse author conversion, and carries structured
 * cues through loops. Host classes are deliberately absent from this module.
 */
final class BbmodelRuntimeAnimationSourceTest {
    private static final String CUBE =
            "{\"name\":\"cube\",\"uuid\":\"u1\",\"type\":\"cube\",\"from\":[0,0,0],\"to\":[8,8,8],"
                    + "\"origin\":[0,0,0],\"faces\":{\"east\":{\"uv\":[0,0,8,8],\"texture\":null}}}";

    /** A group with nonzero initial Z rotation and X scale proves the default base is final-local. */
    private static String project(String animations) {
        return "{\"meta\":{\"format_version\":\"4.10\",\"model_format\":\"free\"},\"name\":\"anim\","
                + "\"resolution\":{\"width\":64,\"height\":32},\"elements\":[" + CUBE + "],"
                + "\"outliner\":[{\"uuid\":\"g\",\"name\":\"body\",\"origin\":[0,0,0],"
                + "\"rotation\":[0,0,30],\"scale\":[1.5,1,1],\"children\":[\"u1\"]}]"
                + (animations == null ? "" : ",\"animations\":" + animations) + "}";
    }

    private static ModelDocument read(String animations) throws Exception {
        return BbmodelJsonImporter.importJson(project(animations).getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(64L << 20), new CancellationToken());
    }

    private static BonePose libraryPose(BbmodelAnimationLibrary library, String clip, double seconds,
                                        double deltaSeconds, double weightMultiplier, BonePose base) {
        float[] rotations = base.rotations();
        float[] translations = base.translations();
        float[] scales = base.scales();
        library.sample(clip, seconds, deltaSeconds, weightMultiplier, rotations, translations, scales);
        return new BonePose(rotations, translations, scales, base.ownHidden(), base.childrenHidden(),
                base.glow(), base.colorsRgba());
    }

    private static void assertSamePose(BonePose expected, BonePose actual, String where) {
        assertArrayEquals(expected.rotations(), actual.rotations(), 0f, where + " rotations");
        assertArrayEquals(expected.translations(), actual.translations(), 0f, where + " translations");
        assertArrayEquals(expected.scales(), actual.scales(), 0f, where + " scales");
        assertArrayEquals(expected.ownHidden(), actual.ownHidden(), where + " ownHidden");
        assertArrayEquals(expected.childrenHidden(), actual.childrenHidden(), where + " childrenHidden");
        assertArrayEquals(expected.glow(), actual.glow(), where + " glow");
        assertArrayEquals(expected.colorsRgba(), actual.colorsRgba(), where + " colors");
    }

    private static void assertSourceMatchesLibrary(BbmodelAnimationSource source, BbmodelAnimationLibrary library,
                                                   String clip, double seconds, double deltaSeconds,
                                                   double weightMultiplier, BonePose base) {
        BonePose expected = libraryPose(library, clip, seconds, deltaSeconds, weightMultiplier, base);
        BonePose actual = weightMultiplier == 1.0
                ? source.sample(clip, seconds, deltaSeconds, base)
                : source.sampleWeighted(clip, seconds, deltaSeconds, base, weightMultiplier);
        assertSamePose(expected, actual, clip + " t=" + seconds + " delta=" + deltaSeconds + " weight=" + weightMultiplier);
    }

    @Test void catalogMirrorsAuthoredClipFieldsInOrder() throws Exception {
        String animations = """
            [{"name":"alpha","loop":"hold","animation_length":2.5,"blend_weight":"0.5 + q.anim_time",
              "anim_time_update":"q.anim_time + 0.25","start_delay":0.125,"override":true,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,30]}}}},
             {"name":"beta","loop":"loop","animation_length":1.0,"blend_weight":0.25,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}}]
            """;
        ModelDocument document = read(animations);
        var library = BbmodelAnimationLibrary.compile(document);
        var source = BbmodelAnimationSource.compile(document, library);

        assertEquals(List.of("alpha", "beta"), source.names(), "authored order is kept");
        assertEquals(List.of("alpha", "beta"), source.clips().stream().map(BbmodelAnimationSource.ClipInfo::name).toList());
        assertEquals(2, source.clipCount());
        assertSame(library, source.library());
        assertEquals(library.boneCount(), source.boneCount());
        assertArrayEquals(document.bindPose().rotations(), source.basePose().rotations(), 0f);
        assertThrows(UnsupportedOperationException.class, () -> source.clips().add(source.clip("alpha")));

        var alpha = source.clip("alpha");
        assertEquals("alpha", alpha.name());
        assertEquals(2.5, alpha.lengthSeconds(), 0.0);
        assertEquals(BbmodelAnimationLibrary.Loop.HOLD, alpha.loop());
        assertEquals(1.0, alpha.blendWeight(), 0.0, "numeric fallback while a Molang weight is authored");
        assertEquals("0.5 + q.anim_time", alpha.blendWeightExpression(), "weight expression travels verbatim");
        assertEquals("q.anim_time + 0.25", alpha.animTimeUpdate(), "anim_time_update travels verbatim");
        assertEquals(0.125, alpha.startDelaySeconds(), 0.0);
        assertTrue(alpha.override());

        var beta = source.clip("beta");
        assertEquals(BbmodelAnimationLibrary.Loop.LOOP, beta.loop());
        assertEquals(0.25, beta.blendWeight(), 0.0);
        assertNull(beta.blendWeightExpression());
        assertNull(beta.animTimeUpdate());
        assertFalse(beta.override());
        assertTrue(source.contains("alpha"));
        assertFalse(source.contains("absent"));
        assertThrows(IllegalArgumentException.class, () -> source.clip("absent"));
        assertThrows(IllegalArgumentException.class, () -> source.sample("absent", 0.0));
    }

    @Test void samplePublishesFinalLocalRenderChannelsWithoutInverseConversion() throws Exception {
        String animations = """
            [{"name":"linear","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,0],"1":[90,60,30]},
                "position":{"0":[0,0,0],"1":[16,8,-4]},
                "scale":{"0":[1,1,1],"1":[2,1.5,0.5]}}}}]
            """;
        ModelDocument document = read(animations);
        var library = BbmodelAnimationLibrary.compile(document);
        var source = BbmodelAnimationSource.compile(document, library);
        var base = document.bindPose();
        assertEquals(Math.toRadians(30.0), base.rotations()[2], 1e-6, "fixture has an initial Z rotation");
        assertEquals(1.5, base.scales()[0], 1e-6, "fixture has an initial X scale");

        for (double time : new double[] {0.0, 0.13, 0.25, 0.5, 0.73, 1.0}) {
            for (double delta : new double[] {0.0, 1.0 / 60.0, 1.0 / 30.0}) {
                assertSourceMatchesLibrary(source, library, "linear", time, delta, 1.0, base);
                assertSourceMatchesLibrary(source, library, "linear", time, delta, 1.0, BonePose.identity(source.boneCount()));
            }
        }

        BonePose atOne = source.sample("linear", 1.0, 1.0 / 60.0);
        assertEquals(Math.toRadians(90.0), atOne.rotations()[0], 1e-6, "rotation is radians, positive author axes");
        assertEquals(Math.toRadians(60.0), atOne.rotations()[1], 1e-6);
        assertEquals(Math.toRadians(60.0), atOne.rotations()[2], 1e-6, "30 deg initial + sampled 30 deg");
        assertEquals(1.0, atOne.translations()[0], 1e-6, "translation is block units: 16 px / 16");
        assertEquals(0.5, atOne.translations()[1], 1e-6);
        assertEquals(-0.25, atOne.translations()[2], 1e-6);
        assertEquals(3.0, atOne.scales()[0], 1e-6, "scale is a multiplier over the base scale");
        assertEquals(1.5, atOne.scales()[1], 1e-6);
        assertEquals(0.5, atOne.scales()[2], 1e-6);

        // Returned arrays are defensive snapshots, not the source's mutable working storage.
        float[] leaked = atOne.rotations();
        leaked[0] = 12345f;
        assertSamePose(atOne, source.sample("linear", 1.0, 1.0 / 60.0), "snapshot isolation");
        assertEquals(Math.toRadians(90.0), source.sample("linear", 1.0, 1.0 / 60.0).rotations()[0], 1e-6);
    }

    @Test void loopOnceAndHoldFollowTheCorePlaybackClampAndWrap() throws Exception {
        String animations = """
            [{"name":"spin","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}},
             {"name":"once","loop":"once","animation_length":2.0,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"2":[0,0,90]}}}},
             {"name":"hold","loop":"hold","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,45]}}}}]
            """;
        var source = BbmodelAnimationSource.compile(read(animations));
        assertSamePose(source.sample("spin", 0.25), source.sample("spin", 1.25), "LOOP wraps by authored length");
        assertSamePose(source.sample("once", 2.0), source.sample("once", 5.0), "ONCE clamps at the last key");
        assertSamePose(source.sample("hold", 1.0), source.sample("hold", 3.0), "HOLD keeps the last key");
        assertEquals(Math.toRadians(45.0), source.sample("spin", 0.5).rotations()[2]
                - source.sample("spin", 0.0).rotations()[2], 1e-6);
    }

    @Test void linearStepCatmullRomMolangAndKeyedBakedTracksMatchCoreSampling() throws Exception {
        String animations = """
            [{"name":"linearArc","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,0],"1":[90,60,30]},
                "position":{"0":[0,0,0],"1":[16,8,-4]},
                "scale":{"0":[1,1,1],"1":[2,1.5,0.5]}}}},
             {"name":"stepped","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":{"post":[0,0,0],"lerp_mode":"step"},"1":[0,0,90]}}}},
             {"name":"spline","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":{"post":[0,0,0],"lerp_mode":"catmullrom"},
                            "0.5":{"post":[0,0,90],"lerp_mode":"catmullrom"},
                            "1":{"post":[0,0,0],"lerp_mode":"catmullrom"}}}}},
             {"name":"exprKeys","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":["q.anim_time * 180","math.sin(q.anim_time) * 30",0],
                            "1":["q.anim_time * 180","math.sin(q.anim_time) * 30",0]}}}},
             {"name":"bakedStep","loop":"hold","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone","keyframes":[
                {"channel":"rotation","time":"0.0","interpolation":"step","data_points":[{"x":0,"y":0,"z":0}]},
                {"channel":"rotation","time":"0.4","interpolation":"step","data_points":[{"x":0,"y":0,"z":90}]},
                {"channel":"rotation","time":"1.0","interpolation":"step","data_points":[{"x":0,"y":0,"z":180}]}
              ]}}},
             {"name":"bakedDefault","loop":"hold","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone","keyframes":[
                {"channel":"position","time":"0.0","data_points":[{"x":0,"y":0,"z":0}]},
                {"channel":"position","time":"0.8","data_points":[{"x":0,"y":16,"z":0}]}
              ]}}}]
            """;
        ModelDocument document = read(animations);
        var library = BbmodelAnimationLibrary.compile(document);
        var source = BbmodelAnimationSource.compile(document, library);
        BonePose identity = BonePose.identity(source.boneCount());
        double[] times = {0.0, 0.071, 0.125, 0.25, 0.333333, 0.499, 0.5, 0.625, 0.75, 0.999, 1.0};

        for (String clip : List.of("linearArc", "stepped", "spline", "exprKeys", "bakedStep", "bakedDefault")) {
            for (double time : times) assertSourceMatchesLibrary(source, library, clip, time, 0.0, 1.0, identity);
        }

        // The probe times prove direct curve evaluation, not a fixed-rate resample.
        BonePose splineQuarter = source.sample("spline", 0.25, 0.0, identity);
        assertEquals(Math.toRadians(50.625), splineQuarter.rotations()[2], 1e-4,
                "Catmull-Rom is the authored uniform cardinal spline");
        assertEquals(0.0, source.sample("stepped", 0.999, 0.0, identity).rotations()[2], 0.0,
                "STEP holds until the next key");
        assertEquals(Math.toRadians(90.0), source.sample("stepped", 1.0, 0.0, identity).rotations()[2], 1e-6);

        // Baked keys whose times are guarded JSON strings: the legacy host time reader saw no numeric
        // timeline and resampled at 30 Hz, while Core still compiles and evaluates these keys directly.
        BonePose held = source.sample("bakedStep", 0.2);
        assertEquals(Math.toRadians(30.0), held.rotations()[2], 1e-6, "base 30 deg only: baked STEP holds zero");
        BonePose jumped = source.sample("bakedStep", 0.7);
        assertEquals(Math.toRadians(120.0), jumped.rotations()[2], 1e-6, "base 30 deg + baked 90 deg");
        BonePose defaultLinear = source.sample("bakedDefault", 0.4, 0.0, identity);
        assertEquals(0.5, defaultLinear.translations()[1], 1e-6, "no lerp_mode means direct linear interpolation");
    }

    @Test void molangWeightAnimTimeUpdateAndFrameDeltaShareOneEvaluation() throws Exception {
        String animations = """
            [{"name":"expr","loop":"loop","animation_length":1.0,"start_delay":0.1,
              "blend_weight":"0.25 + q.anim_time * 0.5",
              "anim_time_update":"q.anim_time + q.delta_time",
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":["q.anim_time * 180","math.sin(q.anim_time) * 30",0],
                            "1":["q.anim_time * 180","math.sin(q.anim_time) * 30",0]}}}},
             {"name":"fallback","loop":"hold","animation_length":1.0,
              "anim_time_update":"0 - q.anim_time * 2",
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,"q.anim_time * 180"],"1":[0,0,"q.anim_time * 180"]}}}},
             {"name":"freeze","loop":"hold","animation_length":1.0,
              "anim_time_update":"q.anim_time * 0",
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,"q.anim_time * 180"],"1":[0,0,"q.anim_time * 180"]}}}}]
            """;
        ModelDocument document = read(animations);

        ScriptBudget libraryBudget = new ScriptBudget(1_000_000L, 64, new CancellationToken());
        ScriptBudget sourceBudget = new ScriptBudget(1_000_000L, 64, new CancellationToken());
        var library = BbmodelAnimationLibrary.compile(document, libraryBudget);
        var source = BbmodelAnimationSource.compile(document, BbmodelAnimationLibrary.compile(document, sourceBudget));
        BonePose base = document.bindPose();

        long libraryBefore = libraryBudget.remainingSteps();
        long sourceBefore = sourceBudget.remainingSteps();
        double seconds = 0.4;
        double delta = 1.0 / 60.0;
        BonePose expected = libraryPose(library, "expr", seconds, delta, 1.0, base);
        BonePose actual = source.sample("expr", seconds, delta);
        assertSamePose(expected, actual, "Molang weight + anim_time_update");
        assertEquals(libraryBefore - libraryBudget.remainingSteps(),
                sourceBefore - sourceBudget.remainingSteps(),
                "the runtime source charges exactly the library's single evaluation, no extra Molang pass");

        double authored = seconds - 0.1;
        double animTime = authored + delta;
        double weight = 0.25 + animTime * 0.5;
        assertEquals(Math.toRadians(animTime * 180.0) * weight, actual.rotations()[0], 1e-5);
        // Molang math.sin takes degrees, like the rest of the Molang numeric surface.
        assertEquals(Math.toRadians(Math.sin(Math.toRadians(animTime)) * 30.0) * weight, actual.rotations()[1], 1e-5);

        BonePose deltaZero = source.sample("expr", seconds, 0.0);
        BonePose deltaThirty = source.sample("expr", seconds, 1.0 / 30.0);
        assertNotEquals(deltaZero.rotations()[0], actual.rotations()[0], "the frame delta reaches anim_time_update");
        assertNotEquals(actual.rotations()[0], deltaThirty.rotations()[0]);

        BonePose identity = BonePose.identity(source.boneCount());
        BonePose fallback = source.sample("fallback", 0.5, 0.0, identity);
        assertEquals(Math.toRadians(90.0), fallback.rotations()[2], 1e-6,
                "a negative anim_time_update falls back to authored time, matching the coded sampler");
        BonePose freeze = source.sample("freeze", 0.5, 0.0, identity);
        assertEquals(0.0, freeze.rotations()[2], 0.0, "a zero anim_time_update freezes Molang keys legitimately");
    }

    @Test void overrideAndSelectionWeightStayFinalLocalAgainstExplicitBase() throws Exception {
        String animations = """
            [{"name":"locked","loop":"loop","animation_length":1.0,"override":true,"blend_weight":0.5,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}}]
            """;
        ModelDocument document = read(animations);
        var library = BbmodelAnimationLibrary.compile(document);
        var source = BbmodelAnimationSource.compile(document, library);
        float[] rotations = source.basePose().rotations();
        float[] translations = source.basePose().translations();
        float[] scales = source.basePose().scales();
        rotations[0] = 0.2f; rotations[1] = -0.1f; rotations[2] = 0.3f;
        translations[0] = 0.4f; translations[1] = 0.5f; translations[2] = 0.6f;
        scales[0] = 2.0f; scales[1] = 3.0f; scales[2] = 4.0f;
        BonePose customBase = new BonePose(rotations, translations, scales,
                source.basePose().ownHidden(), source.basePose().childrenHidden(),
                source.basePose().glow(), source.basePose().colorsRgba());
        float[] customBaseRotations = customBase.rotations();

        double weightMultiplier = 0.5;
        assertSourceMatchesLibrary(source, library, "locked", 0.5, 1.0 / 60.0, weightMultiplier, customBase);
        BonePose pose = source.sampleWeighted("locked", 0.5, 1.0 / 60.0, customBase, weightMultiplier);
        double expectedZ = Math.toRadians(45.0) * 0.5 * 0.5;
        assertEquals(0.0, pose.rotations()[0], 0.0, "override replaces the whole rotation channel");
        assertEquals(0.0, pose.rotations()[1], 0.0);
        assertEquals(expectedZ, pose.rotations()[2], 1e-6, "authored 45 deg * authored 0.5 * selection 0.5");
        assertArrayEquals(customBase.translations(), pose.translations(), 0f, "unauthored position channel stays at base");
        assertArrayEquals(customBase.scales(), pose.scales(), 0f, "unauthored scale channel stays at base");
        assertArrayEquals(customBaseRotations, customBase.rotations(), 0f, "explicit base was not mutated");

        assertThrows(IllegalArgumentException.class,
                () -> source.sampleWeighted("locked", 0.0, 0.0, customBase, -0.1));
        assertThrows(IllegalArgumentException.class,
                () -> source.sample("locked", 0.0, 0.0, BonePose.identity(source.boneCount() + 1)));
        assertThrows(IllegalArgumentException.class, () -> BbmodelAnimationSource.of(library, BonePose.identity(source.boneCount() + 1)));
        String oneBone = "{\"meta\":{\"format_version\":\"4.10\",\"model_format\":\"free\"},\"name\":\"one\","
                + "\"resolution\":{\"width\":16,\"height\":16},\"outliner\":[{\"uuid\":\"g\",\"name\":\"body\",\"origin\":[0,0,0]}]}";
        ModelDocument otherSkeleton = BbmodelJsonImporter.importJson(oneBone.getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(64L << 20), new CancellationToken());
        assertNotEquals(library.boneCount(), otherSkeleton.skeleton().boneCount());
        assertThrows(IllegalArgumentException.class, () -> BbmodelAnimationSource.compile(otherSkeleton, library));
    }

    @Test void cuesAreStructuredPayloadsSortByOccurrenceAndSurviveLoopPasses() throws Exception {
        String animations = """
            [{"name":"events","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0]},
                "sound_effects":{"0.25":{"effect":"note.bell"},"0.5":"note.snare"},
                "particle_effects":{"0.5":{"effect":"minecraft:flame",
                  "locator":"right_hand","pre_effect_script":"v.speed = 2;"}},
                "timeline":{"0.5":"say hello","0.75":["v.a = 1;","v.b = 2;"]}}}},
             {"name":"cueOnly","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone","sound_effects":{"0.5":"note.bell"}}}}]
            """;
        ModelDocument document = read(animations);
        var source = BbmodelAnimationSource.compile(document);

        var first = source.cues("events", 0.0, 0.75);
        assertEquals(List.of("note.bell", "note.snare", "minecraft:flame", "say hello", "v.a = 1;", "v.b = 2;"),
                first.stream().map(BbmodelAnimationSource.EventCue::name).toList());
        assertEquals(List.of(BbmodelAnimationSource.CueKind.SOUND, BbmodelAnimationSource.CueKind.SOUND,
                        BbmodelAnimationSource.CueKind.PARTICLE, BbmodelAnimationSource.CueKind.TIMELINE,
                        BbmodelAnimationSource.CueKind.TIMELINE, BbmodelAnimationSource.CueKind.TIMELINE),
                first.stream().map(BbmodelAnimationSource.EventCue::kind).toList());
        assertEquals(List.of(0.25, 0.5, 0.5, 0.5, 0.75, 0.75),
                first.stream().map(BbmodelAnimationSource.EventCue::timeSeconds).toList());

        var particle = first.stream().filter(c -> c.kind() == BbmodelAnimationSource.CueKind.PARTICLE).findFirst().orElseThrow();
        assertEquals("minecraft:flame", particle.name());
        assertEquals("right_hand", particle.locator());
        assertEquals("v.speed = 2;", particle.preEffectScript());
        assertEquals("right_hand", particle.locatorName().orElseThrow());
        assertEquals("v.speed = 2;", particle.preEffectScriptText().orElseThrow());
        var timeline = first.stream().filter(c -> c.name().equals("say hello")).findFirst().orElseThrow();
        assertEquals(BbmodelAnimationSource.CueKind.TIMELINE, timeline.kind());
        assertNull(timeline.locator());
        assertNull(timeline.preEffectScript());
        assertTrue(timeline.locatorName().isEmpty());

        for (var cue : first) {
            assertFalse(cue.name().contains("ysm.animation_particle("), "no lowered particle text is produced");
            assertFalse(cue.name().contains("animation_particle"), "no lowered particle text is produced");
        }

        var secondPass = source.cues("events", 0.9, 1.6);
        assertEquals(List.of("note.bell", "note.snare", "minecraft:flame", "say hello"),
                secondPass.stream().map(BbmodelAnimationSource.EventCue::name).toList());
        assertEquals(List.of(1.25, 1.5, 1.5, 1.5),
                secondPass.stream().map(BbmodelAnimationSource.EventCue::timeSeconds).toList());
        var loopParticle = secondPass.stream().filter(c -> c.kind() == BbmodelAnimationSource.CueKind.PARTICLE).findFirst().orElseThrow();
        assertEquals("right_hand", loopParticle.locator(), "locator survives the loop pass");
        assertEquals("v.speed = 2;", loopParticle.preEffectScript(), "pre-effect script survives the loop pass");
        assertEquals("say hello", secondPass.get(3).name(), "timeline text survives the loop pass verbatim");

        assertEquals(List.of("note.bell"), source.soundCues("events", 0.0, 0.3).stream()
                .map(BbmodelAnimationSource.EventCue::name).toList());
        assertEquals(1, source.particleCues("events", 0.0, 1.0).size());
        assertEquals(3, source.timelineCues("events", 0.0, 1.0).size());
        assertTrue(source.cues("events", 0.5, 0.5).isEmpty(), "empty window releases nothing");
        assertTrue(source.cues("events", 0.6, 0.5).isEmpty(), "reversed window releases nothing");
        assertThrows(UnsupportedOperationException.class, () -> source.cues("events", 0.0, 1.0).clear());
        assertThrows(IllegalArgumentException.class, () -> source.cues("absent", 0.0, 1.0));

        BonePose cueOnlyBase = source.basePose();
        assertSamePose(cueOnlyBase, source.sample("cueOnly", 0.75), "a cue-only clip leaves the base pose intact");
        assertEquals(List.of("note.bell"), source.cues("cueOnly", 0.0, 1.0).stream()
                .map(BbmodelAnimationSource.EventCue::name).toList());
    }

    @Test void staticDocumentCompilesAnEmptyRuntimeCatalog() throws Exception {
        ModelDocument document = read(null);
        var source = BbmodelAnimationSource.compile(document);
        assertTrue(source.names().isEmpty());
        assertTrue(source.clips().isEmpty());
        assertEquals(0, source.clipCount());
        assertThrows(IllegalArgumentException.class, () -> source.clip("absent"));
        assertThrows(IllegalArgumentException.class, () -> source.sample("absent", 0.0));
    }

    @Test void sameTickCueArraysAreLosslessOrderedListsWithoutOverwrite() throws Exception {
        String animations = """
            [{"name":"dupsum","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0]},
                "sound_effects":{"0.5":["note.bell","note.bell","note.snare"]},
                "particle_effects":{"0.5":["minecraft:flame","minecraft:flame"]},
                "timeline":{"0.5":["v.x = 1;","v.x = 1;","v.y = 2;"]}}}}]
            """;
        var source = BbmodelAnimationSource.compile(read(animations));
        var authored = source.authoredCues("dupsum");
        assertEquals(8, authored.size(), "all same-tick entries, including duplicates, survive");
        assertEquals(List.of("note.bell", "note.bell", "note.snare",
                        "minecraft:flame", "minecraft:flame", "v.x = 1;", "v.x = 1;", "v.y = 2;"),
                authored.stream().map(BbmodelAnimationSource.EventCue::name).toList());
        assertEquals(List.of(BbmodelAnimationSource.CueKind.SOUND, BbmodelAnimationSource.CueKind.SOUND,
                        BbmodelAnimationSource.CueKind.SOUND, BbmodelAnimationSource.CueKind.PARTICLE,
                        BbmodelAnimationSource.CueKind.PARTICLE, BbmodelAnimationSource.CueKind.TIMELINE,
                        BbmodelAnimationSource.CueKind.TIMELINE, BbmodelAnimationSource.CueKind.TIMELINE),
                authored.stream().map(BbmodelAnimationSource.EventCue::kind).toList());
        for (var cue : authored) assertEquals(0.5, cue.timeSeconds(), 0.0);

        var dispatched = source.cues("dupsum", 0.0, 1.0);
        assertEquals(authored.stream().map(BbmodelAnimationSource.EventCue::name).toList(),
                dispatched.stream().map(BbmodelAnimationSource.EventCue::name).toList(),
                "window dispatch preserves the lossless authored order inside each family");
        assertThrows(UnsupportedOperationException.class, () -> authored.remove(0));
    }

    @Test void runtimePoseMatchesCodedPosePlayerWithinLegacyTolerance() throws Exception {
        String animations = """
            [{"name":"parity","loop":"loop","animation_length":1.0,"blend_weight":0.5,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,10],"1":[0,0,110]},
                "position":{"0":[0,0,0],"1":[0,16,0]},
                "scale":{"0":[1,1,1],"1":[2,2,2]}}}}]
            """;
        ModelDocument document = read(animations);
        var source = BbmodelAnimationSource.compile(document);
        BonePose bind = BonePose.identity(source.boneCount());
        var skeleton = document.skeleton();
        var budget = new ScriptBudget(200_000L, 64, new CancellationToken());

        // Same authored motion expressed in the coded/YSM raster: Z rotation stays positive,
        // Y translation is +pixels, scale is a multiplier. This checks the two Core evaluators
        // numerically; no host adapter classes or author-unit write-back participate.
        JsonObject bones = obj("body", obj(
                "rotation", obj("0", List.of(0, 0, 10), "1", List.of(0, 0, 110)),
                "position", obj("0", List.of(0, 0, 0), "1", List.of(0, 16, 0)),
                "scale", obj("0", List.of(1, 1, 1), "1", List.of(2, 2, 2))));
        JsonObject codedRoot = obj("animations", obj("parity", obj(
                "animation_length", 1.0, "loop", true, "blend_weight", 0.5, "bones", bones)));
        var coded = PoseAnimationLibrary.decode(codedRoot, skeleton, budget);
        var player = new PoseAnimationPlayer(coded, bind, 12, 0);
        player.play("parity");

        for (int step = 0; step <= 6; step++) {
            long nanos = (step * 1_000_000_000L + 59) / 60;
            var frame = player.evaluate(step, nanos, new SceneInputs(Map.of()), budget);
            BonePose runtime = source.sample("parity", step / 60.0, 0.0, bind);
            for (int index = 0; index < bind.boneCount() * 3; index++) {
                assertEquals(frame.pose().rotations()[index], runtime.rotations()[index], 1e-4f,
                        "coded/runtime rotation parity step=" + step + " index=" + index);
                assertEquals(frame.pose().translations()[index], runtime.translations()[index], 1e-4f,
                        "coded/runtime translation parity step=" + step + " index=" + index);
                assertEquals(frame.pose().scales()[index], runtime.scales()[index], 1e-4f,
                        "coded/runtime scale parity step=" + step + " index=" + index);
            }
        }
    }

    @Test void legacyHostEulerReserializationExplainsOldToleranceWhileRuntimeSourceStaysExact() throws Exception {
        String animations = """
            [{"name":"arc","loop":"loop","animation_length":1.0,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,0],"1":[90,60,30]}}}}]
            """;
        ModelDocument document = read(animations);
        var library = BbmodelAnimationLibrary.compile(document);
        var source = BbmodelAnimationSource.compile(document, library);

        // Source publishes the library's Core radians directly at an intermediate time: zero conversion.
        double time = 0.125;
        assertSourceMatchesLibrary(source, library, "arc", time, 0.0, 1.0, source.basePose());

        // Model only the removed host adapter's linear-rotation path: sample Core at four subdivisions,
        // convert each to host-storage Euler degrees, linearly interpolate those components, convert
        // back through the coded sampler's YSM signs, and compose as host XYZ. No host class is used.
        double[] from = {0.0, 0.0, 0.0};
        double[] to = {Math.toRadians(90), Math.toRadians(60), Math.toRadians(30)};
        float[][] stored = new float[5][];
        for (int boundary = 0; boundary <= 4; boundary++) {
            double u = boundary / 4.0;
            stored[boundary] = hostStorageDegrees(new double[] {
                    from[0] + (to[0] - from[0]) * u,
                    from[1] + (to[1] - from[1]) * u,
                    from[2] + (to[2] - from[2]) * u});
        }
        double boundaryError = matrixError(
                new double[] {to[0] / 4.0, to[1] / 4.0, to[2] / 4.0}, hostRotations(stored[1]));
        assertTrue(boundaryError > 0.0 && boundaryError < 1e-4,
                "at a sampled subdivision only the degree/float32 round-trip remains (below the old 1e-4 gate)");

        double legacyMiddleError = 0.0;
        for (int segment = 0; segment < 4; segment++) {
            double u = 0.5;
            double t = (segment + u) / 4.0;
            float[] linearStorage = new float[3];
            for (int axis = 0; axis < 3; axis++) {
                linearStorage[axis] = stored[segment][axis] + (stored[segment + 1][axis] - stored[segment][axis]) * (float) u;
            }
            double[] trueCore = {from[0] + (to[0] - from[0]) * t, from[1] + (to[1] - from[1]) * t,
                    from[2] + (to[2] - from[2]) * t};
            legacyMiddleError = Math.max(legacyMiddleError, matrixError(trueCore, hostRotations(linearStorage)));
        }
        assertTrue(legacyMiddleError > 1e-3,
                "between legacy subdivisions, reordered host-storage Euler interpolation is the real error source");
        BonePose runtimeMiddle = source.sample("arc", 0.125, 0.0, BonePose.identity(source.boneCount()));
        double[] core = {Math.toRadians(11.25), Math.toRadians(7.5), Math.toRadians(3.75)};
        for (int axis = 0; axis < 3; axis++) {
            assertEquals((float) core[axis], runtimeMiddle.rotations()[axis], 4e-7f,
                    "runtime channels are the Core evaluation, not a host re-serialization");
        }
    }

    private static float[] hostStorageDegrees(double[] coreRadians) {
        return EulerConventions.toHostStorageDegrees((float) Math.toDegrees(coreRadians[0]),
                (float) Math.toDegrees(coreRadians[1]), (float) Math.toDegrees(coreRadians[2]));
    }

    private static double[] hostRotations(float[] storedDegrees) {
        return new double[] {-Math.toRadians(storedDegrees[0]), -Math.toRadians(storedDegrees[1]),
                Math.toRadians(storedDegrees[2])};
    }

    private static double matrixError(double[] trueCoreZyx, double[] hostStorageXyz) {
        double[] expected = AnimationSampler.toMatrix(trueCoreZyx, AnimationSampler.EulerOrder.ZYX);
        double[] actual = AnimationSampler.toMatrix(hostStorageXyz, AnimationSampler.EulerOrder.XYZ);
        double max = 0.0;
        for (int i = 0; i < 9; i++) max = Math.max(max, Math.abs(expected[i] - actual[i]));
        return max;
    }

    private static JsonObject obj(Object... pairs) {
        var values = new LinkedHashMap<String, JsonValue>();
        for (int index = 0; index < pairs.length; index += 2) {
            values.put((String) pairs[index], json(pairs[index + 1]));
        }
        return new JsonObject(values);
    }

    private static JsonValue json(Object value) {
        if (value instanceof JsonValue json) return json;
        if (value instanceof String text) return new JsonString(text);
        if (value instanceof Boolean flag) return new JsonBoolean(flag);
        if (value instanceof Number number) return new JsonNumber(number.doubleValue());
        if (value instanceof List<?> list) {
            var values = new ArrayList<JsonValue>();
            for (Object item : list) values.add(json(item));
            return new JsonArray(values);
        }
        throw new IllegalArgumentException("Unsupported fixture value: " + value);
    }
}
