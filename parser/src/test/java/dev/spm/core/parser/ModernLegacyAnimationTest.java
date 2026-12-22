package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ModernLegacyAnimationTest {
    private final ResourceBudget budget = new ResourceBudget(8 << 20);

    private static byte[] framed(byte[] data) throws IOException {
        int sum = 0;
        for (byte b : data) sum += b & 255;
        var out = new ByteArrayOutputStream();
        out.write(83); out.write(data); out.write(sum >> 8); out.write(sum);
        return out.toByteArray();
    }
    private static void varint(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7f) != 0) { out.write((value & 0x7f) | 0x80); value >>>= 7; }
        out.write(value);
    }
    private static void i16(ByteArrayOutputStream out, int value) {
        out.write((value >> 8) & 255); out.write(value & 255);
    }
    private static void utf(ByteArrayOutputStream out, String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        varint(out, data.length); out.write(data);
    }
    private static byte[] block(int tag, byte[] body) {
        var out = new ByteArrayOutputStream();
        out.write(tag); varint(out, body.length); out.write(body, 0, body.length);
        return out.toByteArray();
    }

    // Legacy wire tags are the Type enum ordinals of ModelPartAnimation.
    private static final int END = 0, POSE = 1, GESTURE = 2, ROTATION = 3, POS = 4, VIS = 5, COLOR = 6,
            INFO = 7, ENCODING = 8, CTRL_IDS = 9, EXTRA = 10, INTERPOLATION = 11, SCALE = 12,
            LAYER_DEFAULT = 13, ORDER = 14, IS_PROPERTY = 15, GROUP = 16, PROFILE = 17, COMMAND = 18,
            DATA_ENC = 19, MUST_FINISH = 20, SLIDER_OPT = 21, BUTTON_HIDDEN = 22;

    private static void write(ByteArrayOutputStream stream, int tag, byte[] body) {
        stream.writeBytes(block(tag, body));
    }
    private static void pose(ByteArrayOutputStream stream, int ordinal, int id, int flags, String customName) throws IOException {
        var body = new ByteArrayOutputStream();
        body.write(ordinal); body.write(id); body.write(flags);
        if (customName != null) utf(body, customName);
        write(stream, POSE, body.toByteArray());
    }
    private static void gesture(ByteArrayOutputStream stream, int id, String name, int flags) throws IOException {
        var body = new ByteArrayOutputStream();
        body.write(id); utf(body, name); body.write(flags);
        write(stream, GESTURE, body.toByteArray());
    }
    private static void info(ByteArrayOutputStream stream, int id, int count, int frames, int duration, int... cubes) throws IOException {
        var body = new ByteArrayOutputStream();
        body.write(id); body.write(count); body.write(frames); i16(body, duration);
        for (int cube : cubes) varint(body, cube);
        assertEquals(count, cubes.length);
        write(stream, INFO, body.toByteArray());
    }
    private static byte[] componentBlock(int id, int cid, byte[] payload) {
        byte[] body = new byte[payload.length + 2];
        body[0] = (byte) id; body[1] = (byte) cid;
        System.arraycopy(payload, 0, body, 2, payload.length);
        return body;
    }

    private static byte[] animationStream() throws IOException {
        var out = new ByteArrayOutputStream();
        // STANDING (VanillaPose ordinal 1), id 10, flags 0: non-additive, looping default true.
        pose(out, 1, 10, 0, null);
        // Two components: cid 0 maps to cube 10, cid 1 maps to cube 42.
        info(out, 10, 2, 3, 1000, 10, 42);

        // Rotation data is addressed by cid 1 (cube 42): three signed big-endian angle triples.
        var rot = new byte[2 + 18];
        rot[0] = 10; rot[1] = 1;
        int p = 2;
        int[][] angles = {{0, 16384, -16384}, {8192, 32767, 1}, {-8192, -32767, -1}};
        for (int[] frame : angles) for (int angle : frame) {
            rot[p++] = (byte) (angle >> 8); rot[p++] = (byte) angle;
        }
        assertEquals(rot.length, p);
        write(out, ROTATION, rot);

        var pos = new ByteArrayOutputStream();
        int[][] positions = {{682, -682, 341}, {1364, 341, -1364}, {-2046, 0, 0}};
        for (int[] frame : positions) for (int value : frame) i16(pos, value);
        write(out, POS, componentBlock(10, 0, pos.toByteArray()));

        var scale = new ByteArrayOutputStream();
        int[][] scales = {{682, 1364, 2046}, {341, 682, 1364}, {0, 0, 682}};
        for (int[] frame : scales) for (int value : frame) i16(scale, value);
        write(out, SCALE, componentBlock(10, 0, scale.toByteArray()));

        var color = new ByteArrayOutputStream();
        int[][] colors = {{255, 128, 0}, {0, 64, 255}, {10, 20, 30}};
        for (int[] frame : colors) for (int value : frame) color.write(value);
        write(out, COLOR, componentBlock(10, 0, color.toByteArray()));

        // Three frames packed LSB-first: 0x05 -> [true, false, true].
        write(out, VIS, componentBlock(10, 0, new byte[]{0x05}));

        // Priority is a signed byte: 0xFD -> -3. Interpolation LINEAR_LOOP (ordinal 2).
        write(out, EXTRA, new byte[]{10, (byte) 0xFD});
        write(out, INTERPOLATION, new byte[]{10, 2});
        // ANIMATION_DATA_ENC sets gid but is not the layer-control ENCODING tag. POSE/vanilla
        // records are not compiled as ValueTrigger, so tag 21 editor flags are neutral defaults.
        write(out, DATA_ENC, new byte[]{10, 42});
        write(out, MUST_FINISH, new byte[]{10});

        // Legacy-only editor flags are absent from ANIMATION_NEW trigger records, consumed whole.
        write(out, LAYER_DEFAULT, new byte[]{10, (byte) 0x80});
        write(out, ORDER, new byte[]{10, (byte) 0xFE});
        write(out, IS_PROPERTY, new byte[]{10});
        var group = new ByteArrayOutputStream(); group.write(10); utf(group, "layers");
        write(out, GROUP, group.toByteArray());
        write(out, COMMAND, new byte[]{10});
        write(out, SLIDER_OPT, new byte[]{10, 1, 100});
        write(out, BUTTON_HIDDEN, new byte[]{10});

        var ctrl = new byte[2]; ctrl[0] = 7; ctrl[1] = 9;
        write(out, CTRL_IDS, ctrl);
        var profile = new ByteArrayOutputStream(); utf(profile, "profile-a");
        write(out, PROFILE, profile.toByteArray());
        // Unknown enum ordinals read as null upstream and their framed payload is skipped.
        write(out, 250, new byte[]{1, 2, 3});
        out.write(END); // legacy bare ENUM terminator: no length follows
        return out.toByteArray();
    }

    private static byte[] model(byte[] animation) throws IOException {
        var main = new ByteArrayOutputStream();
        main.write(21); main.write(24);
        // One V2 cube (id 10): head parent, 2x2x2, origin at the body centre.
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
        main.write(10); varint(main, animation.length); main.write(animation);
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    private ImportResult parse(byte[] bytes) throws Exception {
        var source = new ModelSource("binary", new ResourceKey("legacy-animation.cpmmodel"),
                key -> new ByteArrayInputStream(bytes));
        return new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()));
    }

    private static ArrayList<JsonObject> objects(JsonObject parent, String key) {
        var list = new ArrayList<JsonObject>();
        for (JsonValue value : ((JsonArray) parent.get(key)).values()) list.add((JsonObject) value);
        return list;
    }
    private static int number(JsonObject object, String key) { return (int) ((JsonNumber) object.get(key)).value(); }
    private static boolean bool(JsonObject object, String key) { return ((JsonBoolean) object.get(key)).value(); }
    private static String string(JsonObject object, String key) { return ((JsonString) object.get(key)).value(); }
    private static JsonObject channel(JsonObject animation, String name, int cube) {
        for (JsonObject channel : objects(animation, "channels")) {
            if (string(channel, "name").equals(name) && number(channel, "cube") == cube) return channel;
        }
        return fail("missing channel " + name + " for cube " + cube);
    }
    private static List<JsonValue> frames(JsonObject channel) {
        assertNotNull(channel.get("frames"), "channel should have frames");
        return ((JsonArray) channel.get("frames")).values();
    }
    private static float angle(int raw) { return (float) (raw / 65535f * 2 * Math.PI); }

    @Test void readsLegacyPoseBlockTenIntoModernAnimationMetadata() throws Exception {
        try (var result = parse(model(animationStream()))) {
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-modern", doc.sourceFormat());
            assertEquals(36, doc.meshes().get(0).indexCount());
            var animations = (JsonObject) doc.metadata().get("animations");
            assertNotNull(animations, "legacy ANIMATION_DATA should populate metadata.animations");
            assertEquals(List.of("animations", "triggers", "staged", "blank", "reset", "profile",
                    "gestureButtons", "parameters", "parameterDefaults", "localParameterDefaults"),
                    new ArrayList<>(animations.keySet()));
            assertEquals(7, number(animations, "blank"));
            assertEquals(9, number(animations, "reset"));
            assertEquals("profile-a", string(animations, "profile"));
            assertTrue(((JsonArray) animations.get("staged")).values().isEmpty());
            assertTrue(((JsonArray) animations.get("gestureButtons")).values().isEmpty());
            assertTrue(((JsonArray) animations.get("parameters")).values().isEmpty());

            var list = objects(animations, "animations");
            assertEquals(1, list.size());
            var an = list.get(0);
            assertEquals(10, number(an, "trigger"));
            assertEquals(-3, number(an, "priority"));
            assertEquals(1000, number(an, "duration"));
            assertFalse(bool(an, "additive"));
            var channels = objects(an, "channels");
            // Only channels that actually have legacy frames are emitted, with their slot ids in the
            // full 13-channel-per-component layout (cid 0 occupies ids 0..12, cid 1 ids 13..25).
            assertEquals(List.of(0, 1, 2, 6, 7, 8, 9, 10, 11, 12, 16, 17, 18), channels.stream().map(c -> number(c, "id")).toList());

            // Component cid 0 -> cube 10; position and scale are signed big-endian i16 / 682.
            float[][] expectedPos = {{1f, -1f, .5f}, {2f, .5f, -2f}, {-3f, 0f, 0f}};
            float[][] expectedScale = {{1f, 2f, 3f}, {.5f, 1f, 2f}, {0f, 0f, 1f}};
            String[] axis = {"X", "Y", "Z"};
            for (int k = 0; k < 3; k++) {
                var px = channel(an, "pos" + axis[k], 10);
                var sx = channel(an, "scale" + axis[k], 10);
            assertEquals("LINEAR_LOOP", string(px, "interpolator"));
            assertEquals("LINEAR_LOOP", string(sx, "interpolator"));
                assertEquals(k, number(px, "id"));
                assertEquals(k + 9, number(sx, "id"));
                for (int f = 0; f < 3; f++) {
                    assertEquals(expectedPos[f][k], (float) ((JsonNumber) frames(px).get(f)).value(), 1e-6f);
                    assertEquals(expectedScale[f][k], (float) ((JsonNumber) frames(sx).get(f)).value(), 1e-6f);
                }
            }
            int[][] expectedColor = {{255, 128, 0}, {0, 64, 255}, {10, 20, 30}};
            for (int k = 0; k < 3; k++) {
                var c = channel(an, "color" + "RGB".charAt(k), 10);
                for (int f = 0; f < 3; f++) assertEquals(expectedColor[f][k], ((JsonNumber) frames(c).get(f)).value(), 0);
            }
            var visible = channel(an, "visible", 10);
            assertEquals(12, number(visible, "id"));
            assertEquals(List.of(new JsonBoolean(true), new JsonBoolean(false), new JsonBoolean(true)), frames(visible));
            assertNull(visible.get("interpolator"));
            for (JsonObject c : channels) {
                int cube = number(c, "cube");
                String name = string(c, "name");
                boolean present = (cube == 10 && (name.startsWith("pos") || name.startsWith("color") || name.startsWith("scale") || name.equals("visible")))
                        || (cube == 42 && name.startsWith("rot"));
                assertTrue(present, "only populated channels are emitted: cube " + cube + " " + name);
                assertNotNull(c.get("frames"));
            }

            // Component cid 1 -> cube 42; rotations are signed i16 / 65535 * 2pi, kept as radians.
            int[][] raw = {{0, 16384, -16384}, {8192, 32767, 1}, {-8192, -32767, -1}};
            for (int k = 0; k < 3; k++) {
                var r = channel(an, "rot" + axis[k], 42);
                assertEquals("LINEAR_LOOP", string(r, "interpolator"));
                for (int f = 0; f < 3; f++) {
                    assertEquals(angle(raw[f][k]), (float) ((JsonNumber) frames(r).get(f)).value(), 1e-6f);
                }
            }
            assertEquals(angle(-1), (float) ((JsonNumber) frames(channel(an, "rotZ", 42)).get(2)).value(), 1e-6f);
            assertEquals(16, number(channel(an, "rotX", 42), "id"));
            assertEquals(18, number(channel(an, "rotZ", 42), "id"));

            var triggers = objects(animations, "triggers");
            assertEquals(1, triggers.size());
            var trigger = triggers.get(0);
            assertEquals(10, number(trigger, "id"));
            assertEquals("builtin", string(trigger, "kind"));
            assertEquals("STANDING", string(trigger, "pose"));
            assertEquals("POSE", string(trigger, "animationType"));
            assertTrue(bool(trigger, "looping"), "POSE headers loop by default");
            assertFalse(bool(trigger, "layerControl"));
            assertFalse(bool(trigger, "bitMask"));
            assertFalse(bool(trigger, "parameterInterpolate"), "tag 21 editor flags only configure ValueTrigger");
            assertTrue(bool(trigger, "mustFinish"));
            assertEquals(-1, number(trigger, "parameter"));
            assertEquals(0, number(trigger, "value"));
            assertEquals(42, number(trigger, "gid"));
            assertNull(trigger.get("stage"));
            assertNull(trigger.get("stageId"));

            // The emitted metadata must be accepted by the existing runtime reader unchanged.
            var registry = dev.spm.core.format.cpm.ModernAnimation.parse(animations);
            assertEquals(1, registry.animations().size());
            assertEquals(1, registry.triggers().size());
            assertEquals(13, registry.animations().get(0).channels().size());
            assertEquals("LINEAR_LOOP", registry.animations().get(0).channels().get(0).curve().interpolation());
        }
        assertEquals(0, budget.used());
    }

    private static List<Integer> table(JsonObject parent, String key) {
        return ((JsonArray) parent.get(key)).values().stream().map(v -> (int) ((JsonNumber) v).value()).toList();
    }

    /** LEGACY EDITOR FLAGS: existing claims in routesLegacyGesturesByFlagsPrefixAndInterpolation. */
    @Test void routesLegacyGesturesByFlagsPrefixAndInterpolation() throws Exception {
        var out = new ByteArrayOutputStream();
        gesture(out, 20, "$layer$Cape", 3); // additive + looping; ENCODING sets layer control + gid
        gesture(out, 21, "$value$Opacity", 0);
        gesture(out, 22, "$pre$Setup", 1);
        gesture(out, 23, "$post$Finish", 2);
        gesture(out, 24, "Wave", 0);
        info(out, 20, 1, 2, 500, 10);
        var pos = new ByteArrayOutputStream();
        i16(pos, 682); i16(pos, 2046); i16(pos, -682);
        i16(pos, 1364); i16(pos, 0); i16(pos, -2046);
        write(out, POS, componentBlock(20, 0, pos.toByteArray()));
        write(out, INTERPOLATION, new byte[]{20, 4}); // NO_INTERPOLATE
        write(out, EXTRA, new byte[]{20, 7});
        write(out, ENCODING, new byte[]{20, 5});
        write(out, MUST_FINISH, new byte[]{20});
        info(out, 21, 0, 2, 500);
        info(out, 22, 0, 2, 500);
        info(out, 23, 0, 2, 500);
        info(out, 24, 0, 2, -200); // signed big-endian short
        write(out, MUST_FINISH, new byte[]{24});
        var profile = new ByteArrayOutputStream(); utf(profile, "");
        write(out, PROFILE, profile.toByteArray());
        out.write(END);

        try (var result = parse(model(out.toByteArray()))) {
            var animations = (JsonObject) result.models().get(0).asset().document().metadata().get("animations");
            assertEquals("", string(animations, "profile"));
            var list = objects(animations, "animations");
            assertEquals(5, list.size());
            assertEquals(List.of(20, 21, 22, 23, 24), list.stream().map(a -> number(a, "trigger")).toList());

            var layer = list.get(0);
            assertEquals(7, number(layer, "priority"));
            assertEquals(500, number(layer, "duration"));
            assertTrue(bool(layer, "additive"));
            var channels = objects(layer, "channels");
            assertEquals(3, channels.size(), "only the three animated position axes are emitted");
            assertEquals(List.of(0, 1, 2), channels.stream().map(c -> number(c, "id")).toList());
            var px = channel(layer, "posX", 10);
            assertEquals("NO_INTERPOLATE", string(px, "interpolator"));
            assertEquals(List.of(new JsonNumber(1), new JsonNumber(2)), frames(px));
            assertEquals(List.of(new JsonNumber(3), new JsonNumber(0)), frames(channel(layer, "posY", 10)));
            assertEquals(List.of(new JsonNumber(-1), new JsonNumber(-3)), frames(channel(layer, "posZ", 10)));
            assertTrue(channels.stream().noneMatch(c -> string(c, "name").startsWith("rot")), "only animated axes are emitted");
            assertTrue(objects(list.get(1), "channels").isEmpty(), "zero components produce no channels");
            assertEquals(-200, number(list.get(4), "duration"));

            var triggers = objects(animations, "triggers");
            assertEquals(List.of(20, 21, 22, 23, 24), triggers.stream().map(t -> number(t, "id")).toList());
            // Legacy trigger compilation follows LegacyAnimationParser.Gesture.register:
            // LAYER is a bit-mask trigger (mask 1, bitMask on), VALUE_LAYER is a byte slider,
            // and plain GESTURE uses its gid as value. POSE/header records remain parameter -1.
            for (var trigger : triggers) {
                assertEquals("gestureHeader", string(trigger, "kind"));
                assertNull(trigger.get("pose"));
                if (string(trigger, "animationType").equals("POSE")) {
                    assertEquals(-1, number(trigger, "parameter"));
                    assertEquals(0, number(trigger, "value"));
                }
            }
            // id 20 $layer$Cape (the only LAYER in this stream) takes the next layer byte id 2
            // in parsedData HashMap order. LAYER has no ValueTrigger: bitMask/value=1, mustFinish kept.
            assertEquals(2, number(triggers.get(0), "parameter"));
            assertEquals(1, number(triggers.get(0), "value"));
            assertTrue(bool(triggers.get(0), "bitMask"));
            assertFalse(bool(triggers.get(0), "parameterInterpolate"));
            assertEquals("LAYER", string(triggers.get(0), "animationType"));
            assertTrue(bool(triggers.get(0), "looping"));
            assertTrue(bool(triggers.get(0), "layerControl"));
            assertTrue(bool(triggers.get(0), "mustFinish"));
            assertEquals(5, number(triggers.get(0), "gid"));
            assertTrue(bool(list.get(0), "additive"), "header additive flag is carried by the animation");

            // id 21 $value$Opacity: the only VALUE_LAYER takes the next layer slot 3. No tag 13
            // -> sync default 0; no tag 21 -> signed maxValue 0 makes interpolateVal default true;
            // ValueTrigger has no value mask and loops (looping=true), mustFinish=false.
            assertEquals(3, number(triggers.get(1), "parameter"));
            assertEquals(0, number(triggers.get(1), "value"));
            assertFalse(bool(triggers.get(1), "bitMask"));
            assertTrue(bool(triggers.get(1), "parameterInterpolate"));
            assertEquals("VALUE_LAYER", string(triggers.get(1), "animationType"));
            assertTrue(bool(triggers.get(1), "looping"));
            assertFalse(bool(triggers.get(1), "mustFinish"));
            assertEquals(-1, number(triggers.get(1), "gid"));
            assertFalse(bool(list.get(1), "additive"));
            assertEquals(0, table(animations, "parameterDefaults").get(3));
            assertEquals(0, table(animations, "parameterDefaults").get(2));

            assertEquals("SETUP", string(triggers.get(2), "animationType"));
            assertTrue(bool(list.get(2), "additive"));
            assertEquals("FINISH", string(triggers.get(3), "animationType"));
            assertFalse(bool(list.get(3), "additive"));
            for (int header = 2; header <= 3; header++) {
                assertEquals(-1, number(triggers.get(header), "parameter"));
                assertEquals(0, number(triggers.get(header), "value"));
                assertFalse(bool(triggers.get(header), "bitMask"));
                assertFalse(bool(triggers.get(header), "parameterInterpolate"));
            }
            assertTrue(((JsonArray) animations.get("staged")).values().isEmpty(),
                    "legacy SETUP/FINISH names are not promoted into ANIMATION_NEW staged records");
            assertEquals("GESTURE", string(triggers.get(4), "animationType"));
            assertFalse(bool(triggers.get(4), "looping"));
            assertTrue(bool(triggers.get(4), "mustFinish"));
            // Plain GESTURE had no ENCODING: Gesture.gid defaults 0 and feeds both gid and value.
            assertEquals(0, number(triggers.get(4), "gid"));
            assertEquals(0, number(triggers.get(4), "value"));
            assertEquals(-1, number(triggers.get(4), "parameter"));

            var registry = dev.spm.core.format.cpm.ModernAnimation.parse(animations);
            assertEquals(5, registry.triggers().size());
            assertEquals("NO_INTERPOLATE", registry.animations().get(0).channels().get(0).curve().interpolation());
        }
        assertEquals(0, budget.used());
    }

    @Test void customPoseHeaderAndDefaultInterpolator() throws Exception {
        var out = new ByteArrayOutputStream();
        pose(out, 0, 30, 1, "My Pose");
        info(out, 30, 1, 1, 100, 10);
        out.write(END);
        try (var result = parse(model(out.toByteArray()))) {
            var animations = (JsonObject) result.models().get(0).asset().document().metadata().get("animations");
            var trigger = objects(animations, "triggers").get(0);
            assertEquals("custom", string(trigger, "kind"));
            assertEquals("CUSTOM_POSE", string(trigger, "animationType"));
            assertEquals("My Pose", string(trigger, "pose"));
            assertTrue(bool(trigger, "looping"));
            assertFalse(bool(trigger, "mustFinish"));
            var an = objects(animations, "animations").get(0);
            assertTrue(bool(an, "additive"));
            var channels = objects(an, "channels");
            assertTrue(channels.isEmpty(), "no legacy data blocks -> no emitted channels");
        }
        assertEquals(0, budget.used());
    }

    @Test void malformedLegacyStreamsAreRejectedAsMalformedWithoutLeakingBudget() throws Exception {
        var badComponent = new ByteArrayOutputStream();
        pose(badComponent, 1, 10, 0, null);
        info(badComponent, 10, 1, 2, 500, 10);
        write(badComponent, POS, new byte[]{10, 5, 0, 0, 0, 0, 0, 0});
        badComponent.write(END);

        var infoBeforeData = new ByteArrayOutputStream();
        pose(infoBeforeData, 1, 10, 0, null);
        write(infoBeforeData, POS, new byte[]{10, 0});
        info(infoBeforeData, 10, 1, 2, 500, 10);
        infoBeforeData.write(END);

        byte[][] badStreams = {
                badComponent.toByteArray(),
                infoBeforeData.toByteArray(),
                new byte[]{7, 5, 0, 0},                                 // truncated framed block
                new byte[]{1, 3, (byte) 255, 1, 0},                     // unknown pose ordinal
                new byte[]{1, 3, 1, 10, 0, 7, 5, 10, 1, 2, 0, 0, 11, 2, 10, 99}, // unknown interpolator
        };
        for (byte[] bad : badStreams) {
            var error = assertThrows(ModelImportException.class, () -> parse(model(bad)));
            assertEquals(ImportErrorCode.MALFORMED_INPUT, error.diagnostic().code());
            assertEquals(0, budget.used());
        }
        // A stream without the legacy END ordinal is incomplete even if all blocks were read.
        var noEnd = new ByteArrayOutputStream();
        pose(noEnd, 1, 10, 0, null);
        info(noEnd, 10, 0, 0, 500);
        var missingEnd = assertThrows(ModelImportException.class, () -> parse(model(noEnd.toByteArray())));
        assertEquals(ImportErrorCode.MALFORMED_INPUT, missingEnd.diagnostic().code());
        assertEquals(0, budget.used());
    }
}
