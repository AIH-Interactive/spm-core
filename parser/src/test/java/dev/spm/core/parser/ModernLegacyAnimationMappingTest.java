package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernAnimation;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Upstream-derived legacy ANIMATION_DATA mapping checks. The synthetic streams encode the rules
 * of tom5454/CustomPlayerModels@8cdeda4 LegacyAnimationParser.Gesture.register / register()
 * (layer parameter ids assigned from 2, mask 1, sync defaults, GESTURE value = gid); the real
 * Krystal sample checks the same rules on the only legacy Modern model in the workspace.
 */
final class ModernLegacyAnimationMappingTest {
    private final ResourceBudget budget = new ResourceBudget(512L << 20);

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
        byte[] data = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        varint(out, data.length); out.write(data);
    }
    private static void write(ByteArrayOutputStream stream, int tag, byte[] body) {
        var out = new ByteArrayOutputStream();
        out.write(tag); varint(out, body.length); out.write(body, 0, body.length);
        stream.writeBytes(out.toByteArray());
    }
    private static final int END = 0, POSE = 1, GESTURE = 2, ROTATION = 3, POS = 4, INFO = 7,
            ENCODING = 8, CTRL_IDS = 9, EXTRA = 10, INTERPOLATION = 11, LAYER_DEFAULT = 13,
            ORDER = 14, PROFILE = 17, DATA_ENC = 19, MUST_FINISH = 20, SLIDER_OPT = 21;
    private static void gesture(ByteArrayOutputStream s, int id, String name, int flags) throws IOException {
        var b = new ByteArrayOutputStream(); b.write(id); utf(b, name); b.write(flags);
        write(s, GESTURE, b.toByteArray());
    }
    private static void pose(ByteArrayOutputStream s, int id, int ordinal, int flags, String custom) throws IOException {
        var b = new ByteArrayOutputStream(); b.write(ordinal); b.write(id); b.write(flags);
        if (custom != null) utf(b, custom);
        write(s, POSE, b.toByteArray());
    }
    private static void info(ByteArrayOutputStream s, int id, int count, int frames, int duration, int... cubes) throws IOException {
        var b = new ByteArrayOutputStream(); b.write(id); b.write(count); b.write(frames); i16(b, duration);
        for (int c : cubes) varint(b, c);
        write(s, INFO, b.toByteArray());
    }
    private static byte[] payload(int id, int cid, byte[] data) {
        byte[] body = new byte[data.length + 2]; body[0] = (byte) id; body[1] = (byte) cid;
        System.arraycopy(data, 0, body, 2, data.length); return body;
    }
    private static void color(ByteArrayOutputStream s, int id, int cid, int[]... frames) throws IOException {
        var b = new ByteArrayOutputStream();
        for (int[] f : frames) for (int c : f) b.write(c);
        write(s, 6, payload(id, cid, b.toByteArray()));
    }
    private static void pos(ByteArrayOutputStream s, int id, int cid, int[]... frames) throws IOException {
        var b = new ByteArrayOutputStream();
        for (int[] f : frames) for (int v : f) i16(b, v);
        write(s, POS, payload(id, cid, b.toByteArray()));
    }

    /** Legacy stream with two LAYER, one VALUE_LAYER, one unencoded plain GESTURE and one encoded one. */
    private static byte[] triggerStream() throws IOException {
        var out = new ByteArrayOutputStream();
        // Default HashMap iteration order for ids 30..35 (capacity 16, key & 15): 32, 33, 34, 35, 30, 31.
        // Layer-capable gestures in that order: Cape(32) -> 2, Glow(33) -> 3, Arm(34) -> 4, Hat(30) -> 5.
        gesture(out, 30, "$layer$Hat", 0); info(out, 30, 0, 1, 1000);
        gesture(out, 31, "wave", 2); info(out, 31, 0, 1, 1000); soft(out, INTERPOLATION, 31, 4);
        gesture(out, 32, "$layer$Cape", 3); info(out, 32, 0, 1, 1000);
        write(out, ENCODING, new byte[]{32, 2}); // layerControl + gid 2 on the Cape LAYER
        write(out, MUST_FINISH, new byte[]{32});
        gesture(out, 33, "$value$Glow", 0); info(out, 33, 1, 2, 1000, 11);
        slider(out, 33, true, 100); write(out, LAYER_DEFAULT, new byte[]{33, 89});
        color(out, 33, 0, new int[]{0, 0, 0}, new int[]{255, 255, 255});
        gesture(out, 34, "$layer$Arm", 0); info(out, 34, 0, 1, 1000);
        write(out, LAYER_DEFAULT, new byte[]{34, (byte) 0x80});
        gesture(out, 35, "command-gesture", 1); info(out, 35, 0, 1, 1000);
        write(out, ENCODING, new byte[]{35, 7});
        out.write(END);
        return out.toByteArray();
    }
    private static void soft(ByteArrayOutputStream s, int tag, int id, int last) { write(s, tag, new byte[]{(byte) id, (byte) last}); }
    private static void slider(ByteArrayOutputStream s, int id, boolean interpolate, int maxRaw) {
        write(s, SLIDER_OPT, new byte[]{(byte) id, (byte) (interpolate ? 1 : 0), (byte) maxRaw});
    }

    private static byte[] model(byte[] animation) throws IOException {
        var main = new ByteArrayOutputStream();
        main.write(21); main.write(24);
        // One V2 cube (id 10): head parent, 2x2x2, origin at the body centre (mirrors ModernLegacyAnimationTest).
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
        main.write(10); varint(main, animation.length); main.write(animation);
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    private static ArrayList<JsonObject> objects(JsonObject parent, String key) {
        var list = new ArrayList<JsonObject>();
        for (JsonValue value : ((JsonArray) parent.get(key)).values()) list.add((JsonObject) value);
        return list;
    }
    private static JsonObject byId(JsonObject root, String array, String field, int wanted) {
        for (var obj : objects(root, array)) {
            if (field != null && ((JsonNumber) obj.get(field)).value() == wanted) return obj;
            if (field == null && ((JsonNumber) obj.get("trigger")).value() == wanted) return obj;
        }
        return fail("missing " + array + " entry " + wanted);
    }
    private static int number(JsonObject object, String key) { return (int) ((JsonNumber) object.get(key)).value(); }
    private static boolean bool(JsonObject object, String key) { return ((JsonBoolean) object.get(key)).value(); }
    private static String string(JsonObject object, String key) { return ((JsonString) object.get(key)).value(); }
    private static int[] defaults(JsonObject root, String key) {
        return ((JsonArray) root.get(key)).values().stream().mapToInt(v -> (int) ((JsonNumber) v).value()).toArray();
    }

    private ImportResult importBytes(byte[] bytes) throws Exception {
        var source = new ModelSource("binary", new ResourceKey("legacy-map.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        return new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()));
    }

    @Test void layerParameterIdsFollowUpstreamOrderAndMaskDefaultsAreExposed() throws Exception {
        try (var result = importBytes(model(triggerStream()))) {
        JsonObject registry = registry(result);
        // LAYER/Value targets follow parsedData HashMap order: Cape(32)->2, Glow(33)->3, Arm(34)->4, Hat(30)->5.
        var cape = byId(registry, "triggers", "id", 32);
        assertEquals("LAYER", string(cape, "animationType"));
        assertEquals(2, number(cape, "parameter"));
        assertEquals(1, number(cape, "value"));
        assertTrue(bool(cape, "bitMask"));
        assertTrue(bool(cape, "looping"), "LayerTrigger always loops");
        assertFalse(bool(cape, "parameterInterpolate"));
        assertTrue(bool(cape, "layerControl"), "ENCODING also sets gid=2 for the layer animation");
        assertEquals(2, number(cape, "gid"));
        assertTrue(bool(cape, "mustFinish"));

        var hat = byId(registry, "triggers", "id", 30);
        assertEquals("LAYER", string(hat, "animationType"));
        assertEquals(5, number(hat, "parameter"));
        assertEquals(1, number(hat, "value"));
        assertTrue(bool(hat, "bitMask"));
        assertTrue(bool(hat, "looping"));
        assertFalse(bool(hat, "mustFinish"));
        assertEquals(-1, number(hat, "gid"));

        var arm = byId(registry, "triggers", "id", 34);
        assertEquals(4, number(arm, "parameter"));
        assertTrue(bool(arm, "bitMask"));
        assertEquals(1, number(arm, "value"));

        var glow = byId(registry, "triggers", "id", 33);
        assertEquals("VALUE_LAYER", string(glow, "animationType"));
        assertEquals(3, number(glow, "parameter"));
        assertEquals(0, number(glow, "value"), "ValueTrigger has no mask value");
        assertFalse(bool(glow, "bitMask"));
        assertTrue(bool(glow, "looping"), "ValueTrigger always loops");
        assertFalse(bool(glow, "mustFinish"), "ValueTrigger never must-finish");
        assertTrue(bool(glow, "parameterInterpolate"), "maxValue 100 != 0 keeps tag 21 interpolateVal=true");
        assertFalse(bool(glow, "layerControl"));

        int[] table = defaults(registry, "parameterDefaults");
        assertEquals(ModernAnimation.PARAMETER_TABLE_SIZE, table.length);
        assertEquals(0, table[0]); assertEquals(0, table[1]); assertEquals(0, table[2]);
        assertEquals(89, table[3], "tag 13 layerDefault on VALUE_LAYER Glow is the sync byte for slot 3");
        assertEquals(128, table[4], "signed byte -128 read as sync byte & 0xff (unsigned 128)");
        assertEquals(0, table[5]);
        assertEquals(ModernAnimation.PARAMETER_TABLE_SIZE, defaults(registry, "localParameterDefaults").length);
        }
        assertEquals(0, budget.used());
    }

    private static JsonObject registry(ImportResult result) {
        var assets = result.models();
        var anims = (JsonObject) assets.get(0).asset().document().metadata().get("animations");
        return anims;
    }

    @Test void gestureValueAndGidShareTheEncodedGidOrDefaultZero() throws Exception {
        try (var result = importBytes(model(triggerStream()))) {
            var root = registry(result);
            var encoded = byId(root, "triggers", "id", 35);
            assertEquals("GESTURE", string(encoded, "animationType"));
            assertEquals(7, number(encoded, "gid"));
            assertEquals(7, number(encoded, "value"), "GestureTrigger(..., g.gid, g.gid, ...)");
            assertEquals(-1, number(encoded, "parameter"));
            assertTrue(bool(encoded, "layerControl"));
            assertFalse(bool(encoded, "looping"));
            assertFalse(bool(encoded, "bitMask"));
            assertFalse(bool(encoded, "parameterInterpolate"));
            var plain = byId(root, "triggers", "id", 31);
            assertEquals("GESTURE", string(plain, "animationType"));
            assertEquals(0, number(plain, "gid"), "Gesture.gid Java default when no encoding tag exists");
            assertEquals(0, number(plain, "value"));
            assertTrue(bool(plain, "looping"));
            assertFalse(bool(plain, "layerControl"));
            assertEquals(0, objects(byId(root, "animations", null, 31), "channels").size(),
                    "GESTURE fixture has zero components, so no channel is emitted");
            assertTrue(((JsonArray) root.get("staged")).values().isEmpty());
            var parsed = ModernAnimation.parse(root);
            assertEquals(6, parsed.triggers().size());
            assertEquals(6, parsed.animations().size());
        }
        assertEquals(0, budget.used());
    }

    @Test void valueLayerInterpolationDefaultsFromMaxValue() throws Exception {
        // Sibling ids 30..33 iterate as 32, 33, 30, 31, so their layer slots are 32->2, 33->3,
        // 30->4, 31->5. Max byte 0x80 is read as signed -128 by java.io.DataInputStream.readByte;
        // only a signed zero selects the forced default, otherwise tag 21 interpolateVal decides.
        var stream = new ByteArrayOutputStream();
        gesture(stream, 30, "$value$Glow", 0); info(stream, 30, 0, 1, 1000);
        slider(stream, 30, false, 0x00); // signed 0 -> interpolate defaults true regardless of flag
        gesture(stream, 31, "$value$NegativeMax", 0); info(stream, 31, 0, 1, 1000);
        slider(stream, 31, false, 127); // signed 127 != 0 -> keep flag false
        gesture(stream, 32, "$value$NoOptions", 0); info(stream, 32, 0, 1, 1000);
        // 0x80 signed -128 != 0: interpolation stays the tag 21 boolean.
        gesture(stream, 33, "$value$HighBit", 0); info(stream, 33, 0, 1, 1000);
        slider(stream, 33, true, 0x80);
        stream.write(END);
        try (var result = importBytes(model(stream.toByteArray()))) {
            var root = registry(result);
            var zeroMax = byId(root, "triggers", "id", 30);
            assertTrue(bool(zeroMax, "parameterInterpolate"), "signed maxValue==0 forces ValueTrigger interpolate on");
            assertEquals(4, number(zeroMax, "parameter"));
            var negativeMax = byId(root, "triggers", "id", 31);
            assertFalse(bool(negativeMax, "parameterInterpolate"), "tag 21 interpolateVal=false + max 127");
            assertEquals(5, number(negativeMax, "parameter"));
            var noOptions = byId(root, "triggers", "id", 32);
            assertTrue(bool(noOptions, "parameterInterpolate"), "absent tag 21 leaves maxValue byte default 0 -> true");
            assertEquals(2, number(noOptions, "parameter"));
            var highBit = byId(root, "triggers", "id", 33);
            assertTrue(bool(highBit, "parameterInterpolate"));
            assertEquals(3, number(highBit, "parameter"));
            int[] table = defaults(root, "parameterDefaults");
            assertEquals(List.of(0, 0, 0, 0, 0, 0), Arrays.stream(table).boxed().toList().subList(0, 6));
            for (var trigger : objects(root, "triggers")) {
                assertEquals("VALUE_LAYER", string(trigger, "animationType"));
                assertFalse(bool(trigger, "bitMask"));
                assertTrue(bool(trigger, "looping"));
                assertFalse(bool(trigger, "mustFinish"));
            }
        }
        assertEquals(0, budget.used());
    }

    private static Path sample() {
        for (String relative : new String[]{"../TestModel/KrystalV1.01.cpmmodel", "../../TestModel/KrystalV1.01.cpmmodel"}) {
            Path p = Path.of(relative);
            if (Files.isRegularFile(p)) return p.toAbsolutePath().normalize();
        }
        return null;
    }

    @Test void realKrystalLegacyMappingAndRuntimeMatchesMoreAnimations() throws Exception {
        Path path = sample();
        assumeTrue(path != null, "workspace TestModel/KrystalV1.01.cpmmodel not present");
        byte[] bytes = Files.readAllBytes(path);
        var token = new CancellationToken();
        var source = new ModelSource("file", new ResourceKey(path.getFileName().toString()), key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            var doc = asset.document();
            var root = (JsonObject) doc.metadata().get("animations");
            var animations = objects(root, "animations");
            var triggers = objects(root, "triggers");
            assertEquals(89, animations.size());
            assertEquals(89, triggers.size());
            assertTrue(((JsonArray) root.get("staged")).values().isEmpty(), "legacy has no INIT_STAGED list to map");
            assertTrue(((JsonArray) root.get("parameters")).values().isEmpty(), "legacy block10 has no PARAMETERS tag");
            int[] table = defaults(root, "parameterDefaults");
            assertEquals(256, table.length);
            assertEquals(0, table[0]); assertEquals(0, table[1]);
            assertEquals(89, table[2], "slot 2 is legacy $value$Eye Glow: tag 13 layerDefault 0x59 fills sync[2]");
            assertEquals(0, table[3], "slot 3 is $layer$Pilot: no tag 13 so sync byte stays Java default 0");
            assertEquals(255, table[4], "slot 4 is $layer$Tribal: tag 13 raw 0xff (-1 byte) fills sync[4]");
            assertEquals(0, table[5]);
            for (int i = 0; i < table.length; i++) if (i != 2 && i != 4) assertEquals(0, table[i], "unused slot " + i);
            assertEquals(0, defaults(root, "localParameterDefaults").length - 256);

            Map<Integer, String> expectedType = new HashMap<>();
            var types = new TreeMap<String,Integer>();
            int layers = 0, values = 0, gestures = 0, setups = 0, finishes = 0, poses = 0, customs = 0;
            for (var t : triggers) {
                String type = string(t, "animationType");
                types.merge(type, 1, Integer::sum);
                int value = number(t, "value");
                switch (type) {
                    case "LAYER" -> {
                        layers++;
                        assertEquals(1, value); assertTrue(bool(t, "bitMask"));
                        assertTrue(bool(t, "looping")); assertTrue(bool(t, "layerControl") == false);
                        assertFalse(bool(t, "parameterInterpolate")); assertFalse(bool(t, "mustFinish"));
                        assertEquals("gestureHeader", string(t, "kind"));
                        assertEquals(-1, number(t, "gid"));
                    }
                    case "VALUE_LAYER" -> {
                        values++;
                        assertEquals(0, value); assertFalse(bool(t, "bitMask"));
                        assertTrue(bool(t, "looping")); assertFalse(bool(t, "mustFinish"));
                        assertTrue(bool(t, "parameterInterpolate"), "Eye Glow tag21 interpolateVal=1 with max 100");
                        assertFalse(bool(t, "layerControl"));
                        assertEquals("gestureHeader", string(t, "kind"));
                    }
                    case "GESTURE" -> {
                        gestures++;
                        assertEquals(24, number(t, "id"));
                        assertEquals(1, value, "only plain gesture: '1.01 by Avoxion' with ENCODING gid 1");
                        assertEquals(1, number(t, "gid"));
                        assertTrue(bool(t, "layerControl"), "ENCODING sets gid=1 and layerControl=true");
                        assertFalse(bool(t, "looping"), "legacy header flags=1 (additive only; looping requires bit 2)");
                        assertFalse(bool(t, "mustFinish"));
                        assertEquals(-1, number(t, "parameter")); assertFalse(bool(t, "bitMask"));
                        assertEquals(0, objects(byId(root, "animations", null, 24), "channels").size());
                        assertTrue(bool(byId(root, "animations", null, 24), "additive"));
                    }
                    case "SETUP" -> { setups++; assertEquals("gestureHeader", string(t, "kind")); assertNull(t.get("stage")); assertEquals(-1, number(t, "parameter")); }
                    case "FINISH" -> { finishes++; assertEquals("gestureHeader", string(t, "kind")); assertNull(t.get("stage")); assertEquals(-1, number(t, "parameter")); }
                    case "POSE" -> { poses++; assertEquals(-1, number(t, "parameter")); assertEquals(0, number(t, "value")); }
                    case "CUSTOM_POSE" -> { customs++; assertEquals("custom", string(t, "kind")); }
                    default -> fail("unexpected legacy animation type " + type);
                }
            }
            assertEquals(2, layers); assertEquals(1, values); assertEquals(1, gestures);
            assertEquals(10, setups); assertEquals(17, finishes); assertEquals(54, poses); assertEquals(4, customs);
            var pilot = byId(root, "triggers", "id", 23);
            var tribal = byId(root, "triggers", "id", 65);
            assertEquals("LAYER", string(pilot, "animationType")); assertEquals(3, number(pilot, "parameter"));
            assertEquals("LAYER", string(tribal, "animationType")); assertEquals(4, number(tribal, "parameter"));
            assertEquals(1, number(pilot, "value")); assertEquals(1, number(tribal, "value"));
            var eye = byId(root, "triggers", "id", 0);
            assertEquals("VALUE_LAYER", string(eye, "animationType")); assertEquals(2, number(eye, "parameter"));
            var leaning = byId(root, "triggers", "id", 32);
            assertEquals("Leaning", string(leaning, "pose")); assertEquals(2, number(leaning, "gid"));
            var looking = byId(root, "triggers", "id", 39);
            assertEquals("Looking", string(looking, "pose")); assertEquals(3, number(looking, "gid"));
            var pretty = byId(root, "triggers", "id", 76);
            assertEquals("Pretty", string(pretty, "pose")); assertEquals(4, number(pretty, "gid"));
            var sitting = byId(root, "triggers", "id", 78);
            assertEquals("Sitting Ground", string(sitting, "pose")); assertEquals(5, number(sitting, "gid"));

            var registry = ModernAnimation.parse(root);
            assertEquals(89, registry.animations().size());
            assertEquals(0, registry.staged().length);
            assertEquals(0, registry.parameterDefault(-1));
            assertEquals(89, registry.parameterDefault(2));
            assertEquals(0, registry.parameterDefault(3));
            assertEquals(255, registry.parameterDefault(4));
            assertTrue(registry.triggers().stream().anyMatch(t -> t.animationType().equals("LAYER") && t.parameter() == 3 && t.value() == 1 && t.bitMask()));
            assertTrue(registry.triggers().stream().anyMatch(t -> t.animationType().equals("GESTURE") && t.value() == 1 && t.gid() == 1));

            try (var session = new ModernSession(asset, budget)) {
                // Bone cube/0 is cube id 10; resolve real cube ids from authored skeleton names.
                int boneCount = session.boneCount();
                var bind = doc.bindPose();
                // No input: LAYER falls back to registry.parameterDefault: param3 default 0 (Pilot off),
                // param4 default 255 (Tribal on because its tag13 raw byte is 0xff).
                var none = session.sample(0, 0, Map.of(), token).pose();
                var pilotOnly = session.sample(1, 0, Map.of("layer.3", 1.0), token).pose();
                assertTrue(diffHidden(none, pilotOnly) > 0, "layer.3=1 must match the mapped LAYER Pilot (id23) and toggle visibility");
                var pilotReplay = session.sample(1, 0, Map.of("layer.3", 1.0), token).pose();
                assertArrayEquals(pilotOnly.ownHidden(), pilotReplay.ownHidden(),
                        "sampling the same tick/partial and inputs again returns the committed frame");
                assertArrayEquals(pilotOnly.rotations(), pilotReplay.rotations());
                // Explicit layer.4=0 disables Tribal, whose default was on: this proves the param4 mapping.
                var tribalOff = session.sample(2, 0, Map.of("layer.4", 0.0), token).pose();
                assertTrue(diffHidden(none, tribalOff) > 0, "layer.4=0 turns the previously default-on mapped Tribal LAYER off");
                // Unencoded layer.3=1 and explicit-on layer.4=255 plus both off later remain stable.
                var bothOn = session.sample(3, 0, Map.of("layer.3", 1.0, "layer.4", 255.0), token).pose();
                var bothOnReplay = session.sample(3, 0, Map.of("layer.3", 1.0, "layer.4", 255.0), token).pose();
                assertArrayEquals(bothOn.ownHidden(), bothOnReplay.ownHidden());
                assertTrue(diffHidden(bothOn, none) > 0);
                // No earlier layer matched the legacy mappings before this fix (parameter=-1/value=0),
                // while these explicit layer.<N> inputs now match real animation and change visibility.
            }
        }
        assertEquals(0, budget.used());
    }

    private static int diffHidden(BonePose a, BonePose b) {
        int d = 0;
        for (int i = 0; i < a.boneCount(); i++) if (a.ownHidden()[i] != b.ownHidden()[i]) d++;
        return d;
    }
}
