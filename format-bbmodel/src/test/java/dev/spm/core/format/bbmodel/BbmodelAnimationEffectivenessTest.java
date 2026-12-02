package dev.spm.core.format.bbmodel;

import dev.spm.core.api.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Every authored timing field must do something.
 *
 * <p>The audit found four fields parsed into {@link BbmodelAnimationLibrary.Clip} and never read by
 * {@code sample}: {@code blend_weight}, {@code start_delay}, {@code anim_time_update} and the cue
 * lists. A caller that reads a value the runtime ignores gets a silently wrong animation, so each of
 * these has a test that fails if the field stops being applied.
 */
final class BbmodelAnimationEffectivenessTest {
    private static final String CUBE =
            "{\"name\":\"cube\",\"uuid\":\"u1\",\"type\":\"cube\",\"from\":[0,0,0],\"to\":[8,8,8],"
                    + "\"origin\":[0,0,0],\"faces\":{\"east\":{\"uv\":[0,0,8,8],\"texture\":null}}}";

    private static String project(String animations) {
        return "{\"meta\":{\"format_version\":\"4.10\",\"model_format\":\"free\"},\"name\":\"anim\","
                + "\"resolution\":{\"width\":64,\"height\":32},\"elements\":[" + CUBE + "],"
                + "\"outliner\":[{\"uuid\":\"g\",\"name\":\"body\",\"origin\":[0,0,0],\"children\":[\"u1\"]}]"
                + (animations == null ? "" : ",\"animations\":" + animations) + "}";
    }
    private static ModelDocument read(String source) throws Exception {
        return BbmodelJsonImporter.importJson(source.getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(64L << 20), new CancellationToken());
    }
    private static float[] pose(BbmodelAnimationLibrary library, String clip, double seconds) {
        float[] rotations = new float[6], translations = new float[6], scales = {1, 1, 1, 1, 1, 1};
        library.sample(clip, seconds, rotations, translations, scales);
        return rotations;
    }

    @Test void blendWeightScalesTheContribution() throws Exception {
        String animations = """
            [{"name":"half","animation_length":1.0,"blend_weight":0.5,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}},
             {"name":"quarter","animation_length":1.0,"blend_weight":"0.25",
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project(animations)));
        assertEquals(Math.toRadians(45.0), pose(library, "half", 1.0)[2], 1e-6, "0.5 weight halves the delta");
        assertEquals(Math.toRadians(22.5), pose(library, "quarter", 1.0)[2], 1e-6, "a Molang weight is evaluated");
        assertTrue(library.clip("half").blendWeight() == 0.5);
    }

    @Test void startDelayHoldsTheClipAtItsFirstKey() throws Exception {
        String animations = """
            [{"name":"late","animation_length":1.0,"start_delay":0.5,
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project(animations)));
        assertEquals(0f, pose(library, "late", 0.5)[2], 0f, "the clip has not started yet");
        assertEquals(Math.toRadians(45.0), pose(library, "late", 1.0)[2], 1e-6, "half of the authored range");
        assertEquals(0.5, library.clip("late").startDelaySeconds(), 0.0);
    }

    @Test void animTimeUpdateReplacesTheMolangTime() throws Exception {
        String animations = """
            [{"name":"shifted","animation_length":1.0,"anim_time_update":"q.anim_time + 0.25",
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,"q.anim_time * 180"]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project(animations)));
        // Without the update this key evaluates to 45 deg at t=0.25; the update moves it to 0.5.
        assertEquals(Math.toRadians(90.0), pose(library, "shifted", 0.25)[2], 1e-4);
        assertNotNull(library.clip("shifted").animTimeUpdate());
    }

    @Test void cueWindowsReportExactlyTheCuesAFrameCrossed() throws Exception {
        String animations = """
            [{"name":"cued","animation_length":1.0,"loop":"loop",
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0]},
                                "sound_effects":{"0.25":{"effect":"note.bell"},"0.75":{"effect":"note.snare"}},
                                "particle_effects":{"0.5":"minecraft:flame"}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(project(animations)));
        var first = library.soundCues("cued", 0.0, 0.5);
        assertEquals(List.of("note.bell"), first.stream().map(BbmodelAnimationLibrary.Cue::name).toList(),
                "only the cue inside the window fires");
        var wrapped = library.soundCues("cued", 0.9, 1.4);
        assertEquals(List.of("note.bell"), wrapped.stream().map(BbmodelAnimationLibrary.Cue::name).toList(),
                "a looping window crosses the cue on its next pass");
        assertEquals(1.25, wrapped.get(0).timeSeconds(), 1e-9);
        assertEquals(1, library.particleCues("cued", 0.4, 0.6).size());
        assertTrue(library.soundCues("cued", 0.5, 0.5).isEmpty(), "an empty window releases nothing");
    }

    @Test void capabilitiesDeclareExactlyWhatIsApplied() throws Exception {
        String animations = """
            [{"name":"full","animation_length":1.0,"loop":"loop","blend_weight":0.5,"start_delay":0.1,
              "anim_time_update":"q.anim_time",
              "animators":{"a":{"name":"body","type":"bone",
                                "rotation":{"0":[0,0,0],"1":[0,0,90]},
                                "position":{"0":[0,0,0],"1":[0,16,0]},
                                "scale":{"0":[1,1,1],"1":[2,2,2]},
                                "sound_effects":{"0.5":{"effect":"note.bell"}},
                                "particle_effects":{"0.5":{"effect":"minecraft:flame"}},
                                "timeline":{"0.5":"say hello"}}}}]
            """;
        var document = read(project(animations));
        var capabilities = BbmodelAnimationLibrary.capabilities(document);
        assertEquals(AnimationCapabilities.Coverage.MEASURED, capabilities.coverage());
        assertEquals(Set.of("rotation", "position", "scale", "blendWeight", "startDelay", "soundCues",
                        "particleCues", "animTimeUpdate"),
                capabilities.effective());
        assertTrue(capabilities.ineffective().contains("timeline"),
                "an archived instruction timeline is declared, not silently dropped");
        assertTrue(capabilities.ineffective().contains("override"));
        // A document with no animation payload reports a measured, empty capability rather than nothing.
        var staticOnly = BbmodelAnimationLibrary.capabilities(read(project(null)));
        assertEquals(AnimationCapabilities.Coverage.MEASURED, staticOnly.coverage());
        assertFalse(staticOnly.any());
    }
}
