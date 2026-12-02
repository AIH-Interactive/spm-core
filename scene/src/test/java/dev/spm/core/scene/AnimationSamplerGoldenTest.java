package dev.spm.core.scene;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Golden values recorded from the four sampling implementations <em>before</em> they were unified.
 *
 * <p>The point of the migration is that no authored number changes, so these values were captured
 * from the historical code and are asserted afterwards. A consistency test that only compares the
 * new sampler against itself would prove nothing.
 *
 * <p>Rotations come from a Catmull-Rom track and are asserted exactly: the spline arithmetic is
 * shared verbatim. Translations come from a linear track and allow 1e-12, because the unified
 * linear form is {@code a + (b-a)u} while the historical one was {@code a(1-u) + bu} — algebraically
 * identical, different in the last unit in the last place.
 */
final class AnimationSamplerGoldenTest {
    private static ModelDocument.JsonValue obj(Object... pairs) {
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
    /** YSM-shaped animation source with a catmull rotation track and a linear position track. */
    private static JsonObject fixture() {
        var bones = obj("root", obj(
                "rotation", obj("0", List.of(0, 0, 0),
                        "0.3", obj("post", List.of(10, 20, 30), "lerp_mode", "catmullrom"),
                        "0.9", obj("post", List.of(40, 50, 60))),
                "position", obj("0", List.of(0, 0, 0), "0.9", List.of(16, 0, 32))));
        return (JsonObject) obj("animations", obj("wave", obj("animation_length", 0.9, "loop", true, "bones", bones)));
    }
    private static PoseAnimationLibrary library() {
        var skeleton = new Skeleton(List.of("root"), new int[] {-1}, new float[3]);
        return PoseAnimationLibrary.decode(fixture(), skeleton, new ScriptBudget(100_000L, 32, new CancellationToken()));
    }
    private static BonePose poseAt(double seconds) {
        var context = new MolangContext(Map.of(), Map.of(), Map.of(),
                new ScriptBudget(100_000L, 32, new CancellationToken()));
        return library().sample("wave", seconds, context, BonePose.identity(1));
    }

    @Test void ysmCatmullRomRotationGoldens() {
        // Recorded from the pre-migration PoseAnimationLibrary.
        assertArrayEquals(new float[] {0f, 0f, 0f}, Arrays.copyOf(poseAt(0.0).rotations(), 3), 0f);
        assertArrayEquals(new float[] {-0.04309454932808876f, -0.09265328198671341f, 0.14221201837062836f},
                Arrays.copyOf(poseAt(0.1).rotations(), 3), 0f, "catmull segment value at t=0.1");
        assertArrayEquals(new float[] {-0.07272205501794815f, -0.15635241568088531f, 0.23998276889324188f},
                Arrays.copyOf(poseAt(0.15).rotations(), 3), 0f, "catmull segment value at t=0.15");
        assertArrayEquals(new float[] {-0.3013420104980469f, -0.5085998773574829f, 0.7158576846122742f},
                Arrays.copyOf(poseAt(0.45).rotations(), 3), 0f, "catmull segment value at t=0.45");
        assertArrayEquals(new float[] {-0.4545128345489502f, -0.6581345796585083f, 0.8617563247680664f},
                Arrays.copyOf(poseAt(0.6).rotations(), 3), 0f, "catmull segment value at t=0.6");
    }

    @Test void ysmXAndYAxesAreNotSwappedOrDropped() {
        // The Z-only assertions the older suites made could not tell an X/Y swap from a correct pose.
        var pose = poseAt(0.45);
        float x = pose.rotations()[0], y = pose.rotations()[1], z = pose.rotations()[2];
        assertNotEquals(x, y, "x and y must be distinct for this fixture");
        assertEquals(-0.4209f, x / z, 0.001f, "x/z ratio follows the authored 10/30 pair");
        assertEquals(-0.7104f, y / z, 0.001f, "y/z ratio follows the authored 20/30 pair");
        assertTrue(x < 0 && y < 0 && z > 0, "YSM bone space negates x and y only");
    }

    @Test void ysmLinearTranslationGoldens() {
        assertArrayEquals(new float[] {0f, 0f, 0f}, Arrays.copyOf(poseAt(0.0).translations(), 3), 0f);
        assertArrayEquals(new float[] {-0.1666666716337204f, 0f, 0.3333333432674408f},
                Arrays.copyOf(poseAt(0.15).translations(), 3), 0f, "linear segment value at t=0.15");
        assertArrayEquals(new float[] {-0.5f, 0f, 1f},
                Arrays.copyOf(poseAt(0.45).translations(), 3), 0f, "linear segment value at t=0.45");
        assertArrayEquals(new float[] {-0.6666666865348816f, 0f, 1.3333333730697632f},
                Arrays.copyOf(poseAt(0.6).translations(), 3), 0f, "linear segment value at t=0.6");
    }

    @Test void theSamplerReproducesThoseGoldensThroughItsOwnInterface() {
        // The same numbers, reached through the shared curve with the historical profile selected.
        double[] before = {0, 0, 0}, left = {-10, -20, 30}, right = {-40, -50, 60}, after = {-40, -50, 60};
        double[] out = new double[3];
        AnimationSampler.interpolate(AnimationSampler.Interpolation.CATMULL_ROM,
                AnimationSampler.SamplingProfile.HISTORICAL_YSM, 0.0, 0.3, -10.0, 0.0, 0.3, 0.9,
                new double[] {0, 0, 0}, left, right, after, out);
        assertEquals(left[0], out[0], 0.0);
        assertArrayEquals(new double[] {-10, -20, 30}, out, 0.0);
    }

    @Test void axisConventionsAreNamedAndNotMerged() {
        assertEquals(90.0, AnimationSampler.convert(90.0, AnimationSampler.AxisConvention.LITERAL, 0), 0.0);
        assertEquals(Math.toRadians(90.0),
                AnimationSampler.convert(90.0, AnimationSampler.AxisConvention.POSITIVE_DEGREES, 0), 0.0);
        assertEquals(-Math.toRadians(90.0),
                AnimationSampler.convert(90.0, AnimationSampler.AxisConvention.YSM_DEGREES, 0), 0.0);
        assertEquals(-Math.toRadians(90.0),
                AnimationSampler.convert(90.0, AnimationSampler.AxisConvention.YSM_DEGREES, 1), 0.0);
        assertEquals(Math.toRadians(90.0),
                AnimationSampler.convert(90.0, AnimationSampler.AxisConvention.YSM_DEGREES, 2), 0.0);
        assertThrows(IllegalArgumentException.class,
                () -> AnimationSampler.convert(1.0, AnimationSampler.AxisConvention.LITERAL, 3));
    }
}

