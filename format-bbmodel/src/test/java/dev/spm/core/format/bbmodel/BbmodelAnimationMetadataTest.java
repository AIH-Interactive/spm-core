package dev.spm.core.format.bbmodel;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ResourceBudget;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Library-level metadata used by the runtime animation source: structured timeline cues, the
 * authored weight expression, weighted sampling and the compatibility constructor of {@code Clip}.
 */
final class BbmodelAnimationMetadataTest {
    private static final String CUBE =
            "{\"name\":\"cube\",\"uuid\":\"u1\",\"type\":\"cube\",\"from\":[0,0,0],\"to\":[8,8,8],"
                    + "\"origin\":[0,0,0],\"faces\":{\"east\":{\"uv\":[0,0,8,8],\"texture\":null}}}";

    private static String project(String animations) {
        return "{\"meta\":{\"format_version\":\"4.10\",\"model_format\":\"free\"},\"name\":\"anim\","
                + "\"resolution\":{\"width\":64,\"height\":32},\"elements\":[" + CUBE + "],"
                + "\"outliner\":[{\"uuid\":\"g\",\"name\":\"body\",\"origin\":[0,0,0],\"children\":[\"u1\"]}]"
                + (animations == null ? "" : ",\"animations\":" + animations) + "}";
    }

    private static ModelDocument read(String animations) throws Exception {
        return BbmodelJsonImporter.importJson(project(animations).getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(64L << 20), new CancellationToken());
    }

    private static float[] identityScales(int components) {
        float[] scales = new float[components];
        Arrays.fill(scales, 1f);
        return scales;
    }

    @Test void timelineCuesStayStructuredVerbatimAndLoopWithTheirText() throws Exception {
        String animations = """
            [{"name":"scripted","loop":"loop","animation_length":1.0,"animators":{"a":{
              "name":"body","type":"bone","rotation":{"0":[0,0,0]},
              "timeline":{"0.25":"say hello","0.5":["v.a = 1;","v.b = 2;"],"0.75":{"script":"v.c = 3;"}}}}}]
            """;
        ModelDocument document = read(animations);
        var library = BbmodelAnimationLibrary.compile(document);
        var clip = library.clip("scripted");
        assertEquals(List.of("say hello", "v.a = 1;", "v.b = 2;", "v.c = 3;"),
                clip.timelineEffects().stream().map(BbmodelAnimationLibrary.Cue::name).toList());
        assertEquals(List.of(0.25, 0.5, 0.5, 0.75),
                clip.timelineEffects().stream().map(BbmodelAnimationLibrary.Cue::timeSeconds).toList());
        assertNull(clip.timelineEffects().get(0).locator());
        assertNull(clip.timelineEffects().get(0).preEffectScript());

        // The archive carries instruction text; execution is still declared unsupported by capabilities.
        assertTrue(BbmodelAnimationLibrary.capabilities(document).ineffective().contains("timeline"));

        var crossed = library.timelineCues("scripted", 0.9, 1.3);
        assertEquals(List.of("say hello"), crossed.stream().map(BbmodelAnimationLibrary.Cue::name).toList(),
                "a cue on the next loop pass is still reported");
        assertEquals(1.25, crossed.get(0).timeSeconds(), 1e-9);
        assertEquals("say hello", crossed.get(0).name(), "the authored text is not lowered or rewritten");
    }

    @Test void particleCueArraysAndOptionalFieldsRemainStructured() throws Exception {
        String animations = """
            [{"name":"burst","animation_length":1.0,"animators":{"a":{
              "name":"body","type":"bone","rotation":{"0":[0,0,0]},
              "particle_effects":{"0.5":[
                "minecraft:flame",
                {"effect":"minecraft:smoke","locator":"right_hand","pre_effect_script":"v.speed = 2;"}
              ]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(animations));
        var cues = library.particleCues("burst", 0.0, 1.0);
        assertEquals(2, cues.size());
        assertEquals("minecraft:flame", cues.get(0).name());
        assertNull(cues.get(0).locator());
        assertNull(cues.get(0).preEffectScript());
        assertEquals("minecraft:smoke", cues.get(1).name());
        assertEquals("right_hand", cues.get(1).locator());
        assertEquals("v.speed = 2;", cues.get(1).preEffectScript());
    }

    @Test void clipCatalogKeepsNumericFallbackAndAuthoredWeightExpressionSeparate() throws Exception {
        String animations = """
            [{"name":"expr","animation_length":1.0,"loop":"hold","blend_weight":"0.25 + q.anim_time",
              "start_delay":0.125,"anim_time_update":"q.anim_time + q.delta_time",
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}},
             {"name":"num","animation_length":1.0,"blend_weight":"0.25",
              "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(animations));
        var expressive = library.clip("expr");
        assertEquals("0.25 + q.anim_time", expressive.blendWeightExpression());
        assertEquals(1.0, expressive.blendWeight(), 0.0, "an expression keeps the library's numeric fallback");
        assertEquals("q.anim_time + q.delta_time", expressive.animTimeUpdate());
        assertEquals("hold", switch (expressive.loop()) {
            case LOOP -> "loop";
            case HOLD -> "hold";
            case ONCE -> "once";
        });

        var numeric = library.clip("num");
        assertNull(numeric.blendWeightExpression(), "a numeric string is a number, not a Molang expression");
        assertEquals(0.25, numeric.blendWeight(), 0.0);
    }

    @Test void contributionWeightScalesAuthoredWeightAndIsValidated() throws Exception {
        String animations = """
            [{"name":"weighted","loop":"loop","animation_length":1.0,"blend_weight":0.5,
              "animators":{"a":{"name":"body","type":"bone",
                "rotation":{"0":[0,0,0],"1":[0,0,90]},
                "position":{"0":[0,0,0],"1":[16,0,0]},
                "scale":{"0":[1,1,1],"1":[2,2,2]}}}}]
            """;
        var library = BbmodelAnimationLibrary.compile(read(animations));
        int components = library.boneCount() * 3;
        float[] rotations = new float[components];
        float[] translations = new float[components];
        float[] scales = identityScales(components);

        library.sample("weighted", 1.0, 0.0, 0.5, rotations, translations, scales);
        assertEquals(Math.toRadians(22.5), rotations[2], 1e-6, "0.5 authored weight times 0.5 binding weight");
        assertEquals(0.25, translations[0], 1e-6, "16 px -> 1 block, then halved by each weight");
        assertEquals(1.25, scales[0], 1e-6, "scale delta is relative to one");

        assertThrows(IllegalArgumentException.class, () -> library.sample("weighted", 1.0, 0.0, -0.1,
                new float[components], new float[components], identityScales(components)));
        assertThrows(IllegalArgumentException.class, () -> library.sample("weighted", 1.0, 0.0,
                Double.NaN, new float[components], new float[components], identityScales(components)));
    }

    @Test void preExistingNineArgumentClipConstructorRemainsUsable() {
        var cue = new BbmodelAnimationLibrary.Cue(0.5, "note.bell");
        var clip = new BbmodelAnimationLibrary.Clip("legacy", 1.0, BbmodelAnimationLibrary.Loop.LOOP, false,
                null, 0.0, 0.5, List.of(cue), List.of());
        assertEquals("legacy", clip.name());
        assertEquals(List.of(cue), clip.soundEffects());
        assertTrue(clip.particleEffects().isEmpty());
        assertTrue(clip.timelineEffects().isEmpty());
        assertNull(clip.blendWeightExpression());
    }
}
