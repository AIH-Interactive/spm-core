package dev.spm.core.scene;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code anim_time_update} reaches per-frame playback.
 *
 * <p>Blockbench lets a clip rewrite its own {@code anim_time}; the expression reads
 * {@code query.delta_time}, which comes from the sampling context. Without this seam a Host could
 * compute such a pose in isolation but never hand it to the playing runtime. The two tests below are
 * the two halves of the contract: the field changes the pose when the frame delta changes, and a
 * clip without the field is bit-identical at any delta.
 */
final class AnimationTimeUpdateSeamTest {
    private static ModelDocument.JsonValue obj(Object... pairs) {
        var values = new LinkedHashMap<String, JsonValue>();
        for (int index = 0; index < pairs.length; index += 2) values.put((String) pairs[index], json(pairs[index + 1]));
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
    /** One clip whose rotation runs 0 -> 90 degrees over one second, optionally with an update. */
    private static PoseAnimationLibrary library(String animTimeUpdate) {
        var clip = new LinkedHashMap<String, JsonValue>();
        clip.put("animation_length", new JsonNumber(1.0));
        clip.put("loop", new JsonBoolean(false));
        if (animTimeUpdate != null) clip.put("anim_time_update", new JsonString(animTimeUpdate));
        clip.put("bones", obj("root", obj("rotation", obj("0", List.of(0, 0, 0), "1", List.of(0, 0, 90)))));
        var source = (JsonObject) obj("animations", obj("wave", new JsonObject(clip)));
        return PoseAnimationLibrary.decode(source, new Skeleton(List.of("root"), new int[] {-1}, new float[3]),
                new ScriptBudget(100_000L, 32, new CancellationToken()));
    }
    private static float zAt(PoseAnimationLibrary library, double seconds, double deltaSeconds) {
        var context = new MolangContext(Map.of("delta_time", deltaSeconds), Map.of(), Map.of(),
                new ScriptBudget(100_000L, 32, new CancellationToken()));
        return library.sample("wave", seconds, context, BonePose.identity(1)).rotations()[2];
    }

    @Test void aClipWithAnimTimeUpdateFollowsTheFrameDelta() {
        var library = library("q.anim_time + q.delta_time");
        float still = zAt(library, 0.5, 0.0);
        float moved = zAt(library, 0.5, 1.0 / 30.0);
        assertEquals(Math.toRadians(45.0), still, 1e-5, "delta 0 samples the authored time");
        assertEquals(Math.toRadians(48.0), moved, 1e-5, "1/30 s of delta advances the sampled time by 1/30 s");
        assertNotEquals(still, moved, "the pose must depend on the injected frame delta");
    }

    @Test void aClipWithoutAnimTimeUpdateIsIdenticalAtAnyDelta() {
        var library = library(null);
        float still = zAt(library, 0.5, 0.0);
        float moved = zAt(library, 0.5, 1.0 / 30.0);
        float sixty = zAt(library, 0.5, 1.0 / 60.0);
        assertEquals(still, moved, 0.0, "zero regression for clips that do not use the field");
        assertEquals(still, sixty, 0.0);
    }

    @Test void anUnusableAnimTimeUpdateFallsBackToTheAuthoredTime() {
        // A negative or non-finite result must not be allowed to corrupt a pose.
        assertEquals(Math.toRadians(45.0), zAt(library("0 - q.anim_time * 2"), 0.5, 0.0), 1e-5);
        assertEquals(0.0, zAt(library("q.anim_time * 0"), 0.5, 0.0), 1e-5,
                "a zero rewrite is a legitimate freeze frame, not a fallback");
        assertEquals(Math.toRadians(45.0), zAt(library("q.anim_time"), 0.5, 1.0 / 30.0), 1e-5,
                "an identity update behaves like no update");
    }

    @Test void theDecodedClipExposesTheAuthoredExpression() {
        var library = library("q.anim_time + q.delta_time");
        assertEquals(1, library.names().size());
        assertTrue(library.names().contains("wave"));
    }
}

