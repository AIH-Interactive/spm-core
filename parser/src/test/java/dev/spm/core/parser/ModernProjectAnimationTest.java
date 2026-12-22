package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernAnimation;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** tom5454 editor-project animation projection, aligned with the binary ANIMATION_NEW registry. */
final class ModernProjectAnimationTest {
    private static final String CONFIG = """
            {"version":1,"elements":[
              {"id":"head","show":true,"pos":{"x":1,"y":2,"z":3},"children":[
                {"name":"hat","storeID":42,"size":{"x":2,"y":3,"z":4},"children":[
                  {"name":"badge","storeID":43,"size":{"x":1,"y":1,"z":1}}
                ]},
                {"name":"plain","storeID":44,"size":{"x":1,"y":1,"z":1}}
              ]}
            ]}
            """;
    private static final String STANDING = """
            {"additive":true,"name":"Standing test","duration":1000,"priority":7,"loop":true,"interpolator":"poly_loop",
             "mustFinish":true,"frames":[
               {"components":[
                 {"storeID":43,"pos":{"x":16,"y":-8,"z":4.5},"rotation":{"x":0,"y":90,"z":-180},
                  "color":"336699","show":true,"scale":{"x":1,"y":2,"z":0.5}}
               ]},
               {"components":[
                 {"storeID":43,"pos":{"x":0,"y":8,"z":-4.5},"rotation":{"x":45,"y":-90,"z":180},
                  "color":"#ff8040","show":false,"scale":{"x":2,"y":4,"z":1}}
               ]}
             ]}
            """;
    private final ResourceBudget budget = new ResourceBudget(8 << 20);
    private final CancellationToken token = new CancellationToken();

    private static byte[] archive(Map<String, String> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private ImportResult importArchive(byte[] bytes) throws IOException {
        var source = new ModelSource("unit", new ResourceKey("sample.cpmproject"),
                key -> new ByteArrayInputStream(bytes));
        return new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token));
    }

    private static List<JsonValue> list(JsonObject obj, String key) {
        return ((JsonArray) obj.get(key)).values();
    }
    private static JsonObject object(JsonValue value) { return (JsonObject) value; }
    private static String string(JsonObject obj, String key) { return ((JsonString) obj.get(key)).value(); }
    private static double number(JsonValue value) { return ((JsonNumber) value).value(); }
    private static boolean flag(JsonObject obj, String key) { return ((JsonBoolean) obj.get(key)).value(); }
    private static List<Double> numbers(JsonObject channel) {
        return ((JsonArray) channel.get("frames")).values().stream().map(ModernProjectAnimationTest::number).toList();
    }
    private static JsonObject channel(JsonObject animation, String name) {
        for (var raw : list(animation, "channels"))
            if (string(object(raw), "name").equals(name)) return object(raw);
        return null;
    }
    private static List<JsonValue> frames(JsonObject channel) {
        return ((JsonArray) channel.get("frames")).values();
    }
    private static JsonObject withType(JsonObject registry, String animationType) {
        JsonValue id = null;
        for (var raw : list(registry, "triggers")) {
            var trigger = object(raw);
            if (string(trigger, "animationType").equals(animationType)) {
                assertNull(id, "one animation per type in this fixture");
                id = trigger.get("id");
            }
        }
        assertNotNull(id, "missing trigger type " + animationType);
        JsonObject match = null;
        for (var raw : list(registry, "animations")) {
            var animation = object(raw);
            if (animation.get("trigger").equals(id)) {
                assertNull(match, "one animation per trigger in this fixture");
                match = animation;
            }
        }
        assertNotNull(match, "missing animation for " + animationType);
        return match;
    }
    private static JsonObject trigger(JsonObject registry, String animationType) {
        for (var raw : list(registry, "triggers"))
            if (string(object(raw), "animationType").equals(animationType)) return object(raw);
        return fail("missing trigger type " + animationType);
    }

    @Test void standingPoseAnimationsMatchBinaryRegistryShapeAndDriveSession() throws Exception {
        var files = new LinkedHashMap<String, String>();
        files.put("config.json", CONFIG);
        files.put("animations/v_standing_a.json", STANDING);
        files.put("skin.png", "skin");
        try (var result = importArchive(archive(files))) {
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-modern", doc.sourceFormat());
            assertEquals(List.of("0/head", "cube/0", "cube/1", "cube/2"), doc.skeleton().names());
            assertEquals(0, doc.skeleton().parent(1));
            assertEquals(1, doc.skeleton().parent(2));
            assertEquals(0, doc.skeleton().parent(3));
            JsonObject registry = object(doc.metadata().get("animations"));
            assertEquals(Set.of("animations", "triggers", "staged", "blank", "reset", "profile", "gestureButtons", "parameters"),
                    registry.values().keySet(), "must be isomorphic to ModernAnimationCodec output");
            assertTrue(list(registry, "staged").isEmpty());
            assertTrue(list(registry, "gestureButtons").isEmpty());
            assertTrue(list(registry, "parameters").isEmpty());
            assertEquals(0, number(registry.get("blank")));
            assertEquals(0, number(registry.get("reset")));
            assertEquals("", string(registry, "profile"));

            var triggers = list(registry, "triggers");
            assertEquals(1, triggers.size());
            var trigger = object(triggers.get(0));
            assertEquals(0, number(trigger.get("id")));
            assertEquals("builtin", string(trigger, "kind"));
            assertEquals("STANDING", string(trigger, "pose"));
            assertEquals("POSE", string(trigger, "animationType"));
            assertTrue(flag(trigger, "looping"));
            assertTrue(flag(trigger, "mustFinish"));
            assertFalse(flag(trigger, "layerControl"));
            assertFalse(flag(trigger, "bitMask"));
            assertFalse(flag(trigger, "parameterInterpolate"));
            assertEquals(-1, number(trigger.get("parameter")));
            assertEquals(-1, number(trigger.get("gid")));
            assertEquals(0, number(trigger.get("value")));

            var animations = list(registry, "animations");
            assertEquals(1, animations.size());
            var animation = object(animations.get(0));
            assertEquals(0, number(animation.get("trigger")));
            assertEquals(7, number(animation.get("priority")));
            assertEquals(1000, number(animation.get("duration")));
            assertTrue(flag(animation, "additive"));
            var channels = list(animation, "channels");
            assertEquals(13, channels.size());
            assertEquals(List.of("posX", "posY", "posZ", "rotX", "rotY", "rotZ",
                    "colorR", "colorG", "colorB", "scaleX", "scaleY", "scaleZ", "visible"),
                    channels.stream().map(raw -> string(object(raw), "name")).toList());
            int index = 0;
            for (var raw : channels) {
                var channel = object(raw);
                assertEquals(index++, number(channel.get("id")));
                assertEquals(11, number(channel.get("cube")), "storeID 43 is the cube/1 badge child");
                if ("visible".equals(string(channel, "name")))
                    assertFalse(channel.containsKey("interpolator"), "visible channels carry boolean frames, no interpolator");
                else assertEquals("POLY_LOOP", string(channel, "interpolator"));
                assertEquals(2, frames(channel).size());
            }
            assertEquals(List.of(16.0, 0.0), numbers(channel(animation, "posX")));
            assertEquals(List.of(-8.0, 8.0), numbers(channel(animation, "posY")));
            assertEquals(List.of(4.5, -4.5), numbers(channel(animation, "posZ")));
            // Editor rotation is degrees; the Modern runtime consumes radians.
            assertEquals(List.of(0.0, Math.toRadians(45)), numbers(channel(animation, "rotX")));
            assertEquals(List.of(Math.toRadians(90), Math.toRadians(-90)), numbers(channel(animation, "rotY")));
            assertEquals(List.of(Math.toRadians(-180), Math.toRadians(180)), numbers(channel(animation, "rotZ")));
            assertEquals(List.of(51.0, 255.0), numbers(channel(animation, "colorR")));
            assertEquals(List.of(102.0, 128.0), numbers(channel(animation, "colorG")));
            assertEquals(List.of(153.0, 64.0), numbers(channel(animation, "colorB")));
            assertEquals(List.of(1.0, 2.0), numbers(channel(animation, "scaleX")));
            assertEquals(List.of(2.0, 4.0), numbers(channel(animation, "scaleY")));
            assertEquals(List.of(0.5, 1.0), numbers(channel(animation, "scaleZ")));
            assertEquals(List.of(true, false), frames(channel(animation, "visible")).stream()
                    .map(v -> ((JsonBoolean) v).value()).toList());

            // The same registry is what ModernSession reads for binary models.
            var parsed = ModernAnimation.parse(registry);
            assertEquals(1, parsed.animations().size());
            assertEquals(1, parsed.triggers().size());
            assertTrue(parsed.triggers().get(0).looping());
            var asset = result.models().get(0).asset();
            int badge = doc.skeleton().names().indexOf("cube/1");
            try (var session = new ModernSession(asset, budget)) {
                int cubeId = 10 + 1;
                session.allowRecolor(cubeId, true);
                var first = session.sample(0, 0, Map.of(), token).pose();
                // Pixels / 16, with Core's local X reflected. Rotation is already radians.
                assertEquals(-1f, first.translationAt(badge, 0), 1e-5);
                assertEquals(-0.5f, first.translationAt(badge, 1), 1e-5);
                assertEquals((float) 4.5 / 16, first.translationAt(badge, 2), 1e-5);
                assertEquals((float) Math.toRadians(90), first.rotationAt(badge, 1), 1e-5);
                assertEquals(-1f, (float) Math.cos(first.rotationAt(badge, 2)), 1e-5, "-180 degrees is pi radians");
                assertEquals(1f, first.scaleAt(badge, 0), 1e-5);
                assertEquals(2f, first.scaleAt(badge, 1), 1e-5);
                assertEquals(0.5f, first.scaleAt(badge, 2), 1e-5);
                assertEquals(0xff996633, first.colorAt(badge));
                assertFalse(first.hiddenAt(badge));
                // Half a 1000 ms duration with two samples lands exactly on the second sample.
                var second = session.sample(10, 0, Map.of(), token).pose();
                assertEquals(0f, second.translationAt(badge, 0), 1e-5);
                assertEquals(0.5f, second.translationAt(badge, 1), 1e-5);
                assertEquals((float) -4.5 / 16, second.translationAt(badge, 2), 1e-5);
                assertEquals((float) Math.toRadians(45), second.rotationAt(badge, 0), 1e-5);
                // Across the 90° → -90° seam, upstream rotation unwrapping selects the continuous
                // branch -90° + 360° = 270° (3π/2), so check the angle modulo 2π.
                assertEquals(0f, (float) Math.cos(second.rotationAt(badge, 1)), 1e-5);
                assertEquals(-1f, (float) Math.sin(second.rotationAt(badge, 1)), 1e-5);
                assertEquals(-1f, (float) Math.cos(second.rotationAt(badge, 2)), 1e-5, "+180 degrees is pi radians");
                assertEquals(2f, second.scaleAt(badge, 0), 1e-5);
                assertEquals(4f, second.scaleAt(badge, 1), 1e-5);
                assertEquals(1f, second.scaleAt(badge, 2), 1e-5);
                assertEquals(0xff4080ff, second.colorAt(badge));
                assertTrue(second.hiddenAt(badge), "show=false hides the cube");
            }
        }
        assertEquals(0, budget.used());
    }

    @Test void missingOrMalformedFrameFieldsDoNotThrowAndKeepFrameAlignment() throws Exception {
        var files = new LinkedHashMap<String, String>();
        files.put("config.json", """
                {"version":1,"elements":[{"id":"head","show":true,"children":[
                  {"name":"one","size":{"x":1,"y":1,"z":1}},
                  {"name":"two","size":{"x":1,"y":1,"z":1}}
                ]}]}
                """);
        files.put("animations/v_standing_partial.json", """
                {"additive":true,"name":"partial","duration":500,"priority":2,"loop":true,"mustFinish":true,"frames":[
                  {"components":[
                    {"pos":{"x":3},"color":"00ff00"},
                    {"rotation":{}},
                    {"show":0,"pos":"not-an-object","rotation":null,"color":"xyz","scale":[]},
                    {"show":1}
                  ]},
                  {"components":[{"storeID":999,"pos":{"x":50,"y":50,"z":50},"show":true}]},
                  {"components":[{"pos":{"x":6},"show":true}]},
                  7
                ]}
                """);
        try (var result = importArchive(archive(files))) {
            var doc = result.models().get(0).asset().document();
            assertEquals(List.of("0/head", "cube/0", "cube/1"), doc.skeleton().names());
            var registry = object(doc.metadata().get("animations"));
            var animation = object(list(registry, "animations").get(0));
            var channels = list(animation, "channels");
            // First component's offset 0 is cube/0, second is cube/1. Every animated cube gets 13 channels.
            assertEquals(26, channels.size());
            var first = object(channels.get(0));
            assertEquals(10, number(first.get("cube")));
            assertEquals("POLY_LOOP", string(first, "interpolator"), "missing interpolator defaults");
            assertEquals(List.of(3.0, 0.0, 6.0, 0.0), numbers(first), "four editor frames stay aligned; missing samples are zero");
            assertEquals(List.of(0.0, 0.0, 0.0, 0.0), numbers(object(channels.get(1))));
            assertEquals(List.of(0.0, 0.0, 0.0, 0.0), numbers(object(channels.get(2))));
            assertFalse(object(channels.get(3)).containsKey("frames"), "cube/0 never authored rotation");
            assertEquals(List.of(0.0, 0.0, 0.0, 0.0), numbers(object(channels.get(6))));
            assertEquals(List.of(255.0, 0.0, 0.0, 0.0), numbers(object(channels.get(7))), "rrggbb maps to green channel");
            assertEquals(List.of(0.0, 0.0, 0.0, 0.0), numbers(object(channels.get(8))));
            for (int name = 9; name <= 11; name++) assertFalse(object(channels.get(name)).containsKey("frames"));
            assertEquals(List.of(false, false, true, false), frames(object(channels.get(12))).stream()
                    .map(v -> ((JsonBoolean) v).value()).toList());
            // cube/1 had only an empty rotation object; it contributes zero-valued frames.
            var secondCube = object(channels.get(13));
            assertEquals(11, number(secondCube.get("cube")));
            assertEquals(List.of(0.0, 0.0, 0.0, 0.0), numbers(object(channels.get(13 + 3))));
            assertFalse(object(channels.get(13 + 12)).containsKey("frames"), "cube/1 never authored visibility");
            // Unknown storeID 999 and non-object frames are skipped; out-of-range ordinal 2 is not a local cube.
        }
        assertEquals(0, budget.used());
    }

    @Test void triggerFamiliesAndInterpolatorsMatchModernNames() throws Exception {
        var files = new LinkedHashMap<String, String>();
        files.put("config.json", """
                {"version":1,"elements":[{"id":"head","show":true,"children":[{"name":"a","storeID":-1}]}]}
                """);
        files.put("animations/v_walking_cycle.json", """
                {"name":"walk","duration":750,"priority":-2,"interpolator":"linear_single","additive":false,"loop":false,
                 "frames":[{"components":[{"storeID":-1,"rotation":{"x":10,"y":20,"z":30}}]}]}
                """);
        files.put("animations/c_wave.json", """
                {"name":"Wave","duration":800,"priority":3,"layerControlled":false,"interpolator":"TRIG_SINGLE",
                 "frames":[{"components":[{"pos":{"x":1,"y":2,"z":3}}]}]}
                """);
        files.put("animations/g_greet.json", """
                {"name":"Greet","duration":900,"priority":4,"loop":true,"mustFinish":true,"interpolator":"unknown",
                 "frames":[{"components":[{"show":true}]}]}
                """);
        files.put("animations/g_layer.json", """
                {"name":"$layer$Shine","duration":900,"priority":5,"group":"hat","layerControlled":true,"layerDefault":0.5,
                 "frames":[{"components":[{"show":true}]}]}
                """);
        files.put("animations/g_layer_flag.json", """
                {"name":"$layer$Flag","duration":900,"priority":5,"layerControlled":true,
                 "frames":[{"components":[{"show":true}]}]}
                """);
        files.put("animations/g_value.json", """
                {"name":"$value$Glow","duration":900,"priority":6,"interpolateVal":false,"maxValue":255,
                 "frames":[{"components":[{"show":true}]}]}
                """);
        files.put("animations/g_pre.json", """
                {"name":"$pre$Prepare","duration":900,"priority":7,"loop":false,
                 "frames":[{"components":[{"show":true}]}]}
                """);
        files.put("animations/g_post.json", """
                {"name":"$post$Finish","duration":900,"priority":8,"mustFinish":true,
                 "frames":[{"components":[{"show":true}]}]}
                """);
        files.put("animations/notes.json", "{not a CPM animation; ignored by extension prefix}");
        files.put("animations/readme.txt", "ignored non-json");
        files.put("anim_enc.json", "{not json either; optional layer encoding is not required");
        files.put("notes/unrelated.json", "{not json}");
        try (var imported = importArchive(archive(files))) {
            var doc = imported.models().get(0).asset().document();
            var registry = object(doc.metadata().get("animations"));
            assertEquals(8, list(registry, "triggers").size());
            assertEquals(8, list(registry, "animations").size());

            var walkingTrigger = trigger(registry, "POSE");
            assertEquals("builtin", string(walkingTrigger, "kind"));
            assertEquals("WALKING", string(walkingTrigger, "pose"));
            assertFalse(flag(walkingTrigger, "looping"));
            assertFalse(flag(walkingTrigger, "mustFinish"));
            var walking = withType(registry, "POSE");
            assertEquals(-2, number(walking.get("priority")));
            assertEquals(750, number(walking.get("duration")));
            assertFalse(flag(walking, "additive"));
            var walkChannels = list(walking, "channels");
            assertEquals(13, walkChannels.size());
            for (int c = 0; c < walkChannels.size(); c++) {
                var walkChannel = object(walkChannels.get(c));
                if (c < 12) assertEquals("LINEAR_SINGLE", string(walkChannel, "interpolator"));
                else assertFalse(walkChannel.containsKey("interpolator"), "visible channels carry boolean frames, no interpolator");
            }
            assertEquals(List.of(10.0), numbers(channel(walking, "rotX")).stream().mapToDouble(Double::doubleValue)
                    .map(Math::toDegrees).mapToObj(v -> (double) Math.round(v * 1e6) / 1e6).toList());

            var customTrigger = trigger(registry, "CUSTOM_POSE");
            assertEquals("custom", string(customTrigger, "kind"));
            assertEquals("CUSTOM:Wave", string(customTrigger, "pose"));
            assertFalse(flag(customTrigger, "layerControl"));
            var custom = withType(registry, "CUSTOM_POSE");
            assertEquals("TRIG_SINGLE", string(object(list(custom, "channels").get(0)), "interpolator"));
            assertEquals(List.of(1.0), numbers(channel(custom, "posX")), "TRIG_SINGLE has a single sampled value");

            var gestureTrigger = trigger(registry, "GESTURE");
            assertEquals("named", string(gestureTrigger, "kind"));
            assertEquals(1, number(gestureTrigger.get("parameter")));
            assertEquals(0, number(gestureTrigger.get("value")), "first distinct bare gesture name gets input value 0");
            assertTrue(flag(gestureTrigger, "looping"));
            assertTrue(flag(gestureTrigger, "mustFinish"));
            assertEquals(-1, number(gestureTrigger.get("gid")));
            var gesture = withType(registry, "GESTURE");
            assertEquals("POLY_LOOP", string(object(list(gesture, "channels").get(0)), "interpolator"), "unknown interpolator defaults");
            assertEquals(List.of(true), frames(channel(gesture, "visible")).stream()
                    .map(v -> ((JsonBoolean) v).value()).toList());
            assertEquals(4, number(gesture.get("priority")));

            var groupLayer = trigger(registry, "LAYER");
            assertEquals("named", string(groupLayer, "kind"));
            assertTrue(flag(groupLayer, "layerControl"));
            assertFalse(flag(groupLayer, "bitMask"));
            assertEquals(1, number(groupLayer.get("value")), "group options start after the injected None option");
            JsonObject flagLayer = null;
            int layers = 0;
            for (var raw : list(registry, "triggers")) {
                var candidate = object(raw);
                if (!string(candidate, "animationType").equals("LAYER")) continue;
                layers++;
                if (flag(candidate, "bitMask")) flagLayer = candidate;
            }
            assertTrue(layers >= 2, "grouped and toggle layers are distinct triggers");
            assertNotNull(flagLayer, "non-group layer is a bit-masked toggle");
            assertEquals(1, number(flagLayer.get("value")));

            var valueTrigger = trigger(registry, "VALUE_LAYER");
            assertEquals("named", string(valueTrigger, "kind"));
            assertFalse(flag(valueTrigger, "parameterInterpolate"), "interpolateVal=false is preserved");
            assertTrue(number(valueTrigger.get("parameter")) >= 0, "value layer is addressable as a runtime parameter");
            assertEquals(0, number(valueTrigger.get("value")));

            var setupTrigger = trigger(registry, "SETUP");
            var finishTrigger = trigger(registry, "FINISH");
            assertEquals("named", string(setupTrigger, "kind"));
            assertEquals("named", string(finishTrigger, "kind"));
            assertFalse(flag(setupTrigger, "looping"));
            assertFalse(flag(setupTrigger, "mustFinish"));
            assertTrue(flag(finishTrigger, "mustFinish"));
            assertFalse(flag(valueTrigger, "looping"));
        }
        assertEquals(0, budget.used());
    }

    @Test void oldProjectWithoutAnimationsKeepsMetadataWithoutKey() throws Exception {
        var files = new LinkedHashMap<String, String>();
        files.put("config.json", "{\"version\":1,\"elements\":[{\"id\":\"head\",\"show\":true}]}");
        files.put("skin.png", "skin");
        files.put("unrelated.txt", "ignored");
        try (var imported = importArchive(archive(files))) {
            var doc = imported.models().get(0).asset().document();
            assertEquals("cpm-modern", doc.sourceFormat());
            assertFalse(doc.metadata().containsKey("animations"));
            assertEquals(2, doc.metadata().size());
            assertEquals(1, number(doc.metadata().get("version")));
            assertEquals("head", string(object(list(doc.metadata(), "elements").get(0)), "id"));
            try (var skin = imported.resources().open(new ResourceKey("skin.png"))) {
                assertArrayEquals("skin".getBytes(StandardCharsets.UTF_8), skin.readAllBytes());
            }
        }
        assertEquals(0, budget.used());
    }
}
