package dev.spm.core.format.bbmodel;

import dev.spm.core.api.*;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Host contract for animation parity: a plain {@code .bbmodel} with no avatar metadata and no
 * Lua must arrive as geometry, textures and evaluable keyframes, and the library must sample them
 * exactly like the Figura runtime did.
 */
final class BbmodelAnimationLibraryTest {
    private static final String CUBE =
            "{\"name\":\"cube\",\"uuid\":\"u1\",\"type\":\"cube\",\"from\":[0,0,0],\"to\":[8,8,8],"
                    + "\"origin\":[0,0,0],\"faces\":{\"east\":{\"uv\":[0,0,8,8],\"texture\":null}}}";

    private static String project(String version, String animations) {
        return "{\"meta\":{\"format_version\":\"" + version + "\",\"model_format\":\"free\"},\"name\":\"anim\","
                + "\"resolution\":{\"width\":64,\"height\":32},\"elements\":[" + CUBE + "],"
                + "\"outliner\":[{\"uuid\":\"g\",\"name\":\"body\",\"origin\":[0,0,0],\"children\":[\"u1\"]}]"
                + (animations == null ? "" : ",\"animations\":" + animations) + "}";
    }

    /** One clip with all three channels, a step key, cues and controller state. */
    private static final String FULL_ANIMATIONS = """
        [{"name":"wave","loop":"loop","animation_length":1.0,
          "animators":{
            "a1":{"name":"body","type":"bone",
                  "rotation":{"0":[0,0,0],"0.5":[0,0,90],"1":[0,0,180]},
                  "position":{"0":[0,0,0],"1":[16,0,0]},
                  "scale":{"0":[1,1,1],"1":[2,2,2]},
                  "sound_effects":{"0.25":{"effect":"note.bell"}},
                  "particle_effects":{"0.75":"minecraft:flame"}}}},
         {"name":"once","loop":"once","animation_length":2.0,
          "animators":{"a1":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"2":[0,0,90]}}}}]
        """;

    private static ModelDocument read(String source) throws Exception {
        return BbmodelJsonImporter.importJson(source.getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(64L << 20), new CancellationToken());
    }
    private static ModelDocument animProject() throws Exception {
        return read(project("4.10", FULL_ANIMATIONS));
    }

    @Test void plainProjectKeepsAnimationsControllersAndResolutionInMetadata() throws Exception {
        String source = project("4.10", FULL_ANIMATIONS).replace("\"outliner\"",
                "\"animation_controllers\":[{\"name\":\"ctrl\",\"states\":{\"idle\":{\"animations\":[\"wave\"]}}}],\"outliner\"");
        var document = read(source);
        assertInstanceOf(ModelDocument.JsonArray.class, document.metadata().get("animations"));
        assertEquals(2, ((ModelDocument.JsonArray) document.metadata().get("animations")).values().size());
        assertInstanceOf(ModelDocument.JsonArray.class, document.metadata().get("animation_controllers"),
                "controllers stay archival data a Host can drive itself");
        var resolution = assertInstanceOf(ModelDocument.JsonObject.class, document.metadata().get("resolution"));
        assertEquals(64.0, ((ModelDocument.JsonNumber) resolution.get("width")).value());
        assertEquals(32.0, ((ModelDocument.JsonNumber) resolution.get("height")).value());
        // The animation payload is passed through verbatim rather than pre-baked.
        var first = (ModelDocument.JsonObject) ((ModelDocument.JsonArray) document.metadata().get("animations")).values().get(0);
        assertInstanceOf(ModelDocument.JsonObject.class, first.get("animators"));
    }

    @Test void everyFormatVersionCompilesTheSameClip() throws Exception {
        for (String version : List.of("4.0", "4.5", "4.9", "4.10", "5.0")) {
            var library = BbmodelAnimationLibrary.compile(read(project(version, FULL_ANIMATIONS)));
            assertEquals(List.of("wave", "once"), library.names(), version);
            assertEquals(1.0, library.lengthSeconds("wave"), 1e-9, version);
            assertEquals(BbmodelAnimationLibrary.Loop.LOOP, library.loop("wave"), version);
            assertEquals(BbmodelAnimationLibrary.Loop.ONCE, library.loop("once"), version);
            float[] rotations = new float[6], translations = new float[6], scales = {1, 1, 1, 1, 1, 1};
            library.sample("wave", 0.25, rotations, translations, scales);
            // Halfway between the 0 deg and 90 deg keys, in radians, on the Z axis only.
            assertEquals(Math.toRadians(45.0), rotations[2], 1e-6, version);
            assertEquals(0f, rotations[0], 0f, version);
            assertEquals(4.0 / 16.0, translations[0], 1e-6, version);
            assertEquals(1.25f, scales[2], 1e-6, version);
        }
    }

    @Test void stepKeysHoldThePreviousValueUntilTheNextKey() throws Exception {
        String animations = """
            [{"name":"snap","animation_length":1.0,
              "animators":{"a1":{"name":"body","type":"bone",
                "rotation":{"0":{"post":[0,0,0],"lerp_mode":"step"},"1":[0,0,90]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project("4.10", animations)));
        float[] rotations = new float[6];
        library.sample("snap", 0.99, rotations, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        assertEquals(0f, rotations[2], 0f, "a step key holds its value until the next key");
        float[] atEnd = new float[6];
        library.sample("snap", 1.0, atEnd, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        assertEquals(Math.toRadians(90.0), atEnd[2], 1e-6);
    }

    @Test void catmullRomKeysCurveBetweenKeysInsteadOfInterpolatingLinearly() throws Exception {
        String animations = """
            [{"name":"arc","animation_length":1.0,
              "animators":{"a1":{"name":"body","type":"bone",
                "rotation":{"0":{"post":[0,0,0],"lerp_mode":"catmullrom"},
                            "0.5":{"post":[0,0,90],"lerp_mode":"catmullrom"},
                            "1":{"post":[0,0,0],"lerp_mode":"catmullrom"}}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project("4.10", animations)));
        float[] rotations = new float[6];
        library.sample("arc", 0.25, rotations, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        // Catmull-Rom through (0, 0, 90, 0) at u=0.5 is 50.625 deg; linear would be 45.
        assertEquals(Math.toRadians(50.625), rotations[2], 1e-4);
    }

    @Test void molangKeyframesAreEvaluatedAgainstAnimationTime() throws Exception {
        String animations = """
            [{"name":"spin","animation_length":1.0,
              "animators":{"a1":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,"q.anim_time * 180"]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project("4.10", animations)));
        float[] rotations = new float[6];
        library.sample("spin", 0.5, rotations, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        assertEquals(Math.toRadians(90.0), rotations[2], 1e-4);
    }

    @Test void loopOnceAndHoldHaveTheirAuthoredPlaybackSemantics() throws Exception {
        var library = BbmodelAnimationLibrary.compile(animProject());
        float[] rotations = new float[6];
        library.sample("wave", 1.25, rotations, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        assertEquals(Math.toRadians(45.0), rotations[2], 1e-6, "LOOP wraps past the author length");
        float[] clamped = new float[6];
        library.sample("once", 5.0, clamped, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        assertEquals(Math.toRadians(90.0), clamped[2], 1e-6, "ONCE clamps at the last key");
        assertEquals(2.0, library.lengthSeconds("once"), 1e-9);
    }

    @Test void overrideReplacesInsteadOfAddingToTheBindPose() throws Exception {
        String animations = """
            [{"name":"pose","override":true,"animation_length":1.0,
              "animators":{"a1":{"name":"body","type":"bone","rotation":{"0":[0,0,30]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project("4.10", animations)));
        float[] rotations = {1, 1, 1, 1, 1, 1};
        library.sample("pose", 0.0, rotations, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        assertEquals(Math.toRadians(30.0), rotations[2], 1e-6);
        assertEquals(0f, rotations[0], 0f, "override replaces the whole channel instead of adding to it");
    }

    @Test void soundAndParticleCuesCarryTheirAuthoredTimes() throws Exception {
        var library = BbmodelAnimationLibrary.compile(animProject());
        var clip = library.clip("wave");
        assertEquals(1, clip.soundEffects().size());
        assertEquals(0.25, clip.soundEffects().get(0).timeSeconds(), 1e-9);
        assertEquals("note.bell", clip.soundEffects().get(0).name());
        assertEquals(1, clip.particleEffects().size());
        assertEquals("minecraft:flame", clip.particleEffects().get(0).name());
        assertNull(clip.animTimeUpdate(), "an absent anim_time_update is not invented");
    }

    @Test void malformedInputIsRejectedButAStaticModelCompilesEmpty() throws Exception {
        var staticOnly = BbmodelAnimationLibrary.compile(read(project("4.10", null)));
        assertEquals(0, staticOnly.clipCount());
        assertTrue(staticOnly.names().isEmpty());
        var library = BbmodelAnimationLibrary.compile(animProject());
        assertThrows(IllegalArgumentException.class, () -> library.sample("absent", 0.0,
                new float[6], new float[6], new float[6]));
        assertThrows(IllegalArgumentException.class, () -> library.sample("wave", 0.0,
                new float[3], new float[6], new float[6]));
        assertFalse(library.contains("absent"));
        assertTrue(library.contains("wave"));
    }

    @Test void animatorsNamingAnUnknownBoneAreDroppedWhileCuesSurvive() throws Exception {
        String animations = """
            [{"name":"wave","animation_length":1.0,
              "animators":{"ghost":{"name":"absent","type":"bone",
                                    "rotation":{"0":[0,0,90]},
                                    "sound_effects":{"0.5":{"effect":"note.bell"}}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project("4.10", animations)));
        assertEquals(1, library.clipCount());
        assertEquals(1, library.clip("wave").soundEffects().size());
        float[] rotations = new float[6];
        library.sample("wave", 0.0, rotations, new float[6], new float[] {1, 1, 1, 1, 1, 1});
        assertArrayEquals(new float[6], rotations, "a track for an unknown bone moves nothing");
    }
}
