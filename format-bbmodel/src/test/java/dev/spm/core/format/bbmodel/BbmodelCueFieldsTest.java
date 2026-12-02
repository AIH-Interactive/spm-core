package dev.spm.core.format.bbmodel;

import dev.spm.core.api.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Cue metadata travels verbatim.
 *
 * <p>A particle cue names its locator and may carry a pre-effect script, and both are the author's
 * strings: a Host that spawns particles must read them rather than derive a name. The record gained
 * two components in 1.3.6, so the two-argument constructor and the optional accessors are part of the
 * contract as well.
 */
final class BbmodelCueFieldsTest {
    private static final String CUBE =
            "{\"name\":\"cube\",\"uuid\":\"u1\",\"type\":\"cube\",\"from\":[0,0,0],\"to\":[8,8,8],"
                    + "\"origin\":[0,0,0],\"faces\":{\"east\":{\"uv\":[0,0,8,8],\"texture\":null}}}";

    private static BbmodelAnimationLibrary library(String animatorExtras) throws Exception {
        String source = "{\"meta\":{\"format_version\":\"4.10\",\"model_format\":\"free\"},\"name\":\"anim\","
                + "\"resolution\":{\"width\":64,\"height\":32},\"elements\":[" + CUBE + "],"
                + "\"outliner\":[{\"uuid\":\"g\",\"name\":\"body\",\"origin\":[0,0,0],\"children\":[\"u1\"]}],"
                + "\"animations\":[{\"name\":\"burst\",\"animation_length\":1.0,\"animators\":{\"a\":{"
                + "\"name\":\"body\",\"type\":\"bone\",\"rotation\":{\"0\":[0,0,0]}," + animatorExtras + "}}}]}";
        var document = BbmodelJsonImporter.importJson(source.getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(64L << 20), new CancellationToken());
        return BbmodelAnimationLibrary.compile(document);
    }

    @Test void particleCuesCarryTheAuthoredLocatorAndPreEffectScript() throws Exception {
        var cues = library("\"particle_effects\":{\"0.5\":{\"effect\":\"minecraft:flame\","
                + "\"locator\":\"right_hand\",\"pre_effect_script\":\"v.speed = 2;\"}}")
                .clip("burst").particleEffects();
        assertEquals(1, cues.size());
        var cue = cues.get(0);
        assertEquals("minecraft:flame", cue.name());
        assertEquals("right_hand", cue.locator());
        assertEquals("v.speed = 2;", cue.preEffectScript());
        assertEquals("right_hand", cue.locatorName().orElseThrow());
        assertEquals("v.speed = 2;", cue.preEffectScriptText().orElseThrow());
    }

    @Test void aCueWithoutTheOptionalFieldsReportsNullRatherThanInventingThem() throws Exception {
        var cues = library("\"particle_effects\":{\"0.5\":{\"effect\":\"minecraft:flame\"}}")
                .clip("burst").particleEffects();
        assertEquals(1, cues.size());
        assertNull(cues.get(0).locator(), "an absent locator is not an empty locator");
        assertNull(cues.get(0).preEffectScript());
        assertTrue(cues.get(0).locatorName().isEmpty());
        assertTrue(cues.get(0).preEffectScriptText().isEmpty());
    }

    @Test void soundCuesKeepTheTwoFieldShape() throws Exception {
        var cues = library("\"sound_effects\":{\"0.25\":{\"effect\":\"note.bell\"}}")
                .clip("burst").soundEffects();
        assertEquals(1, cues.size());
        assertEquals("note.bell", cues.get(0).name());
        assertNull(cues.get(0).locator());
        assertNull(cues.get(0).preEffectScript());
    }

    @Test void thePreExistingTwoArgumentConstructorStillWorks() {
        var cue = new BbmodelAnimationLibrary.Cue(0.5, "minecraft:flame");
        assertEquals(0.5, cue.timeSeconds());
        assertEquals("minecraft:flame", cue.name());
        assertNull(cue.locator());
        assertNull(cue.preEffectScript());
        // The four-argument canonical form is the new shape.
        var full = new BbmodelAnimationLibrary.Cue(0.5, "minecraft:flame", "locator", "v.x=1;");
        assertEquals("locator", full.locator());
        assertEquals("v.x=1;", full.preEffectScript());
    }
}
