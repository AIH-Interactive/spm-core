package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernAnimation;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Modern PARAMETERS (tag 12) default tables and ValueTrigger timing.
 * Upstream reference: parts/anim/ParameterDetails.java, io/IOHelper.java and
 * animation/AnimationTrigger.java at tom5454/CustomPlayerModels@8cdeda4.
 */
class ModernTriggerDefaultsTest {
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
    private static void svarint(ByteArrayOutputStream out, int value) {
        boolean negative = value < 0; int magnitude = Math.abs(value);
        int first = magnitude & 0x3f;
        if (negative) first |= 0x40;
        magnitude >>>= 6;
        if (magnitude != 0) { out.write(first | 0x80); while (magnitude > 0) { int b = magnitude & 0x7f; magnitude >>>= 7; out.write(magnitude != 0 ? b | 0x80 : b); } }
        else out.write(first);
    }
    private static byte[] block(int tag, byte[] body) throws IOException {
        var out = new ByteArrayOutputStream();
        out.write(tag); varint(out, body.length); out.write(body);
        return out.toByteArray();
    }
    private static byte[] byteArray(int[] values) {
        var out = new ByteArrayOutputStream();
        varint(out, values.length);
        for (int value : values) out.write(value);
        return out.toByteArray();
    }
    /** IOHelper.writeByteArray bytes for both tables, as written by ParameterDetails.write. */
    private static byte[] parameterBody(int[] sync, int[] local) throws IOException {
        var body = new ByteArrayOutputStream();
        body.write(byteArray(sync));
        body.write(byteArray(local));
        return body.toByteArray();
    }
    private static int[] syncTable() {
        int[] table = new int[256];
        for (int i = 0; i < table.length; i++) table[i] = (i * 73 + 29) & 255;
        return table;
    }
    private static int[] localTable() {
        int[] table = new int[256];
        for (int i = 0; i < table.length; i++) table[i] = (251 - i * 97) & 255;
        return table;
    }
    private static int[] padded(int... prefix) {
        int[] table = new int[256];
        System.arraycopy(prefix, 0, table, 0, prefix.length);
        return table;
    }
    private static byte[] modelWithAnimations(byte[] stream) throws IOException {
        var main = new ByteArrayOutputStream();
        main.write(21); main.write(24);
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
        main.write(23); varint(main, stream.length); main.write(stream);
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }
    private static byte[] stream(byte[] parameterBlock) throws IOException {
        var out = new ByteArrayOutputStream();
        out.write(block(2, new byte[0]));                 // NEW_TRIGGER id 0
        var init = new ByteArrayOutputStream();
        init.write(4);                                    // AnimationType.VALUE_LAYER ordinal
        init.write(2 | 8);                                // LOOPING | PARAM_INTERPOLATE
        varint(init, 200);                                // parameter index (unsigned varint)
        init.write(7);                                    // compared value
        out.write(block(5, init.toByteArray()));           // INIT_PARAMETER_TRIGGER
        if (parameterBlock != null) out.write(parameterBlock);
        out.write(block(0, new byte[0]));                 // END
        return out.toByteArray();
    }

    private ImportResult importAnimations(byte[] animationStream) throws Exception {
        byte[] bytes = modelWithAnimations(animationStream);
        var source = new ModelSource("binary", new ResourceKey("trigger-defaults.cpmmodel"),
                key -> new ByteArrayInputStream(bytes));
        return new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()));
    }
    private static JsonObject registryMetadata(ImportResult result) {
        var doc = result.models().get(0).asset().document();
        assertEquals("cpm-modern", doc.sourceFormat());
        var animations = assertInstanceOf(JsonObject.class, doc.metadata().get("animations"));
        return animations;
    }
    private static int[] jsonTable(JsonObject obj, String key) {
        var raw = assertInstanceOf(JsonArray.class, obj.get(key), key + " should be a numeric table");
        var values = raw.values();
        int[] table = new int[values.size()];
        for (int i = 0; i < table.length; i++) {
            var number = assertInstanceOf(JsonNumber.class, values.get(i), key + "[" + i + "]");
            double value = number.value();
            assertEquals(Math.rint(value), value, "table entries are integral");
            assertTrue(value >= 0 && value <= 255, key + " entries are unsigned bytes");
            table[i] = (int) value;
        }
        return table;
    }

    @Test void decodesVarIntPrefixedParameterDefaultsAndExposesThemInMetadataAndRegistry() throws Exception {
        int[] sync = syncTable(), local = localTable();
        byte[] body = parameterBody(sync, local);
        assertEquals(2 + 256 + 2 + 256, body.length, "256 encodes as a two-byte VarInt");

        try (var result = importAnimations(stream(block(12, body)))) {
            JsonObject registry = registryMetadata(result);
            assertEquals(Set.of("animations", "triggers", "staged", "blank", "reset", "profile",
                    "gestureButtons", "parameters", "parameterDefaults", "localParameterDefaults"),
                    registry.keySet(), "legacy fields stay; defaults are additive");
            assertArrayEquals(sync, jsonTable(registry, "parameterDefaults"));
            assertArrayEquals(local, jsonTable(registry, "localParameterDefaults"));
            assertEquals(256, ((JsonArray) registry.get("parameterDefaults")).values().size());
            assertEquals(256, ((JsonArray) registry.get("localParameterDefaults")).values().size());
            // The compatibility array still records the opaque encoded count as before.
            var opaque = ((JsonArray) registry.get("parameters")).values();
            assertEquals(1, opaque.size());
            assertEquals(body.length, ((JsonNumber) opaque.get(0)).value());

            // Signed bytes on the wire must be interpreted unsigned: 0xFF -> 255, never -1.
            assertTrue(Arrays.stream(sync).anyMatch(v -> v > 127));
            assertTrue(Arrays.stream(local).anyMatch(v -> v > 127));

            var parsed = ModernAnimation.parse(registry);
            assertArrayEquals(sync, parsed.parameterDefaults());
            assertArrayEquals(local, parsed.localParameterDefaults());
            // Both getters return defensive copies of the immutable snapshot.
            parsed.parameterDefaults()[0] = 99;
            parsed.localParameterDefaults()[0] = 99;
            assertArrayEquals(sync, parsed.parameterDefaults());
            assertArrayEquals(local, parsed.localParameterDefaults());
            assertEquals(29, parsed.parameterDefaults()[0]);
            assertEquals(sync[200], parsed.parameterDefault(200));
            assertEquals(local[200], parsed.localParameterDefault(200));
            assertEquals(0, parsed.parameterDefault(-1), "upstream getDefaultParam returns 0 out of range");
            assertEquals(0, parsed.parameterDefault(256));
            assertEquals(0, parsed.localParameterDefault(-1));
            assertEquals(0, parsed.localParameterDefault(256));
            assertEquals(212, parsed.parameterDefaults()[255], "full 256-byte table is retained, last unsigned byte 0xD4");
            assertEquals(sync[255], parsed.parameterDefaults()[255]);

            // Trigger metadata is unchanged; its parameter id addresses the decoded default table.
            var triggers = ((JsonArray) registry.get("triggers")).values();
            assertEquals(1, triggers.size());
            JsonObject trigger = (JsonObject) triggers.get(0);
            assertEquals(0, ((JsonNumber) trigger.get("id")).value());
            assertEquals("parameter", ((JsonString) trigger.get("kind")).value());
            assertEquals("VALUE_LAYER", ((JsonString) trigger.get("animationType")).value());
            assertEquals(200, ((JsonNumber) trigger.get("parameter")).value());
            assertEquals(7, ((JsonNumber) trigger.get("value")).value());
            assertEquals(-1, ((JsonNumber) trigger.get("gid")).value());
            assertTrue(((JsonBoolean) trigger.get("looping")).value());
            assertFalse(((JsonBoolean) trigger.get("bitMask")).value());
            assertTrue(((JsonBoolean) trigger.get("parameterInterpolate")).value());
            assertFalse(((JsonBoolean) trigger.get("layerControl")).value());
            assertFalse(((JsonBoolean) trigger.get("mustFinish")).value());
        }
        assertEquals(0, budget.used());

        // For completeness, upstream's per-byte values through the real parsed ids: 200 -> 37, 255 -> 212.
        assertEquals(37, new ModernAnimation.Registry(List.of(), List.of(), new int[0], 0, 0, "", sync, local)
                .parameterDefault(200));
        assertEquals(212, new ModernAnimation.Registry(List.of(), List.of(), new int[0], 0, 0, "", sync, local)
                .parameterDefault(255));
    }

    @Test void shortTablesAreZeroPaddedAndAbsentOrDefaultTablesAreSafeZeros() throws Exception {
        // Upstream ParameterDetails.DEFAULT is sync = 2 zero bytes, local = 0 bytes;
        // allocByteSync may append more sync bytes and leaves local empty. readByteArray's
        // argument is a maximum length, so these legitimate short arrays must be accepted.
        int[] shortSync = {0, 0};
        int[] defaultLocal = {};
        try (var result = importAnimations(stream(block(12, parameterBody(shortSync, defaultLocal))))) {
            JsonObject registry = registryMetadata(result);
            assertArrayEquals(new int[256], jsonTable(registry, "parameterDefaults"));
            assertArrayEquals(new int[256], jsonTable(registry, "localParameterDefaults"));
            var parsed = ModernAnimation.parse(registry);
            assertEquals(0, parsed.parameterDefault(0));
            assertEquals(0, parsed.parameterDefault(255));
            assertEquals(4, ((JsonNumber) ((JsonArray) registry.get("parameters")).values().get(0)).value());
        }
        try (var result = importAnimations(stream(block(12, parameterBody(new int[]{127, 128, 255}, new int[]{9, 8}))))) {
            JsonObject registry = registryMetadata(result);
            assertArrayEquals(padded(127, 128, 255), jsonTable(registry, "parameterDefaults"));
            assertArrayEquals(padded(9, 8), jsonTable(registry, "localParameterDefaults"));
            var parsed = ModernAnimation.parse(registry);
            assertEquals(127, parsed.parameterDefault(0));
            assertEquals(128, parsed.parameterDefault(1));
            assertEquals(255, parsed.parameterDefault(2));
            assertEquals(0, parsed.parameterDefault(3));
            assertEquals(9, parsed.localParameterDefault(0));
            assertEquals(8, parsed.localParameterDefault(1));
            assertEquals(0, parsed.localParameterDefault(2));
        }
        // Tag 12 omitted altogether: ParameterDetails.DEFAULT applies (all zeros).
        try (var result = importAnimations(stream(null))) {
            JsonObject registry = registryMetadata(result);
            assertTrue(((JsonArray) registry.get("parameters")).values().isEmpty());
            assertArrayEquals(new int[256], jsonTable(registry, "parameterDefaults"));
            assertArrayEquals(new int[256], jsonTable(registry, "localParameterDefaults"));
            var parsed = ModernAnimation.parse(registry);
            assertEquals(0, parsed.parameterDefault(0));
            assertEquals(0, parsed.localParameterDefault(0));
        }
        // Legacy/metadata produced before this extension lacks the keys entirely.
        var legacy = ModernAnimation.parse(new JsonObject(Map.of("animations", new JsonArray(List.of()),
                "triggers", new JsonArray(List.of()), "staged", new JsonArray(List.of()),
                "blank", new JsonNumber(0), "reset", new JsonNumber(0), "profile", new JsonString(""))));
        assertArrayEquals(new int[256], legacy.parameterDefaults());
        assertArrayEquals(new int[256], legacy.localParameterDefaults());
        assertEquals(0, legacy.parameterDefault(0));
        // The original six-component constructor still compiles and yields zero defaults.
        var empty = new ModernAnimation.Registry(List.of(), List.of(), new int[0], 0, 0, "");
        assertArrayEquals(new int[256], empty.parameterDefaults());
        assertArrayEquals(new int[256], empty.localParameterDefaults());
        assertEquals(0, empty.parameterDefault(12));
        assertEquals(0, empty.localParameterDefault(12));
        assertEquals(empty, legacy);
        // Parsing hand-written JSON also zero-pads short arrays.
        var shortFields = new LinkedHashMap<String, JsonValue>();
        shortFields.put("parameterDefaults", new JsonArray(List.of(new JsonNumber(5), new JsonNumber(250))));
        shortFields.put("localParameterDefaults", new JsonArray(List.of(new JsonNumber(254))));
        var shortJson = ModernAnimation.parse(new JsonObject(shortFields));
        assertEquals(5, shortJson.parameterDefault(0));
        assertEquals(250, shortJson.parameterDefault(1));
        assertEquals(0, shortJson.parameterDefault(2));
        assertEquals(254, shortJson.localParameterDefault(0));
        assertEquals(0, shortJson.localParameterDefault(1));
        // Malformed JSON tables are rejected rather than silently truncated or wrapped.
        for (String key : List.of("parameterDefaults", "localParameterDefaults")) {
            assertThrows(IllegalArgumentException.class, () -> ModernAnimation.parse(new JsonObject(Map.of(key,
                    new JsonArray(List.of(new JsonNumber(256)))))), key + " > 255");
            assertThrows(IllegalArgumentException.class, () -> ModernAnimation.parse(new JsonObject(Map.of(key,
                    new JsonArray(List.of(new JsonNumber(-1)))))), key + " < 0");
            assertThrows(IllegalArgumentException.class, () -> ModernAnimation.parse(new JsonObject(Map.of(key,
                    new JsonArray(List.of(new JsonNumber(1.5)))))), key + " fractional");
            assertThrows(IllegalArgumentException.class, () -> ModernAnimation.parse(new JsonObject(Map.of(key,
                    new JsonArray(List.of(new JsonString("7")))))), key + " non-numeric");
            var tooLong = new ArrayList<JsonValue>();
            for (int i = 0; i < 257; i++) tooLong.add(new JsonNumber(0));
            assertThrows(IllegalArgumentException.class, () -> ModernAnimation.parse(new JsonObject(Map.of(key,
                    new JsonArray(tooLong)))), key + " too long");
        }
        assertThrows(IllegalArgumentException.class, () -> new ModernAnimation.Registry(List.of(), List.of(),
                new int[0], 0, 0, "", new int[]{0, 256}, null));
        assertEquals(0, budget.used());
    }

    @Test void malformedParameterBlocksFailAsClearMalformedInputWithoutLeakingBudget() throws IOException {
        int[] full = syncTable();
        var oversized = new byte[514];
        var oversizeOut = new ByteArrayOutputStream();
        varint(oversizeOut, 257);
        byte[] oversizePrefix = oversizeOut.toByteArray();
        System.arraycopy(oversizePrefix, 0, oversized, 0, oversizePrefix.length);

        var trailing = new ByteArrayOutputStream();
        trailing.write(byteArray(new int[]{5})); trailing.write(byteArray(new int[]{6})); trailing.write(7);

        var badVarint = new ByteArrayOutputStream();
        badVarint.write(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01});

        var missingLocal = new ByteArrayOutputStream();
        missingLocal.write(byteArray(full));

        var truncatedLength = new ByteArrayOutputStream();
        truncatedLength.write(0x80);

        var malformedSigned = new ByteArrayOutputStream();
        malformedSigned.write(byteArray(new int[]{0x7f, 0x80, 0xff})); // legitimate unsigned bytes
        malformedSigned.write((byte) 0x80); // local defaults length prefix is cut off mid-VarInt
        // 0x80 0x80 0x80 0x80 0x01 is a valid VarInt for 268435456, far above the 256 max.
        var localLengthOverflow = allBytes(byteArray(full), new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01});

        List<Map.Entry<String, byte[]>> cases = new ArrayList<>();
        cases.add(Map.entry("exceeds maximum 256", oversized));
        var truncatedSyncBody = new ByteArrayOutputStream();
        varint(truncatedSyncBody, 256); truncatedSyncBody.write(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
        cases.add(Map.entry("sync defaults: truncated array, declared 256 bytes but only 10 remain", truncatedSyncBody.toByteArray()));

        var truncatedLocal = new ByteArrayOutputStream();
        truncatedLocal.write(byteArray(full)); varint(truncatedLocal, 256); truncatedLocal.write(new byte[]{1, 2, 3, 4, 5, 6, 7});
        cases.add(Map.entry("local defaults: truncated array, declared 256 bytes but only 7 remain", truncatedLocal.toByteArray()));

        cases.add(Map.entry("missing local defaults", missingLocal.toByteArray()));
        cases.add(Map.entry("invalid or truncated length prefix", badVarint.toByteArray()));
        cases.add(Map.entry("invalid or truncated length prefix", truncatedLength.toByteArray()));
        cases.add(Map.entry("local defaults: invalid or truncated length prefix", malformedSigned.toByteArray()));
        cases.add(Map.entry("local defaults: array length 268435456 exceeds maximum 256", localLengthOverflow));
        cases.add(Map.entry("trailing bytes after local defaults", trailing.toByteArray()));

        for (var entry : cases) {
            byte[] bytes = modelWithAnimations(stream(block(12, entry.getValue())));
            var source = new ModelSource("binary", new ResourceKey("bad-parameters.cpmmodel"), key -> new ByteArrayInputStream(bytes));
            var error = assertThrows(ModelImportException.class, () -> new SpmModelParser().importModel(new ImportRequest(
                    source, FormatHint.AUTO, DecodePolicy.conservative(), budget, new CancellationToken())), entry.getKey());
            assertEquals(ImportErrorCode.MALFORMED_INPUT, error.diagnostic().code());
            assertTrue(error.getMessage().contains("Modern PARAMETERS"), "diagnostic names the block: " + error.getMessage());
            assertTrue(error.getMessage().contains(entry.getKey()), "diagnostic should explain: " + error.getMessage());
            assertEquals(0, budget.used());
        }
        // A malformed outer length prefix still belongs to the generic framed decoder.
        var noLocalLength = new ByteArrayOutputStream();
        noLocalLength.write(byteArray(full)); noLocalLength.write(0x80);
        byte[] bytes = modelWithAnimations(stream(block(12, noLocalLength.toByteArray())));
        var source = new ModelSource("binary", new ResourceKey("bad-local-length.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var lengthError = assertThrows(ModelImportException.class, () -> new SpmModelParser().importModel(new ImportRequest(
                source, FormatHint.AUTO, DecodePolicy.conservative(), budget, new CancellationToken())));
        assertEquals(ImportErrorCode.MALFORMED_INPUT, lengthError.diagnostic().code());
        assertTrue(lengthError.getMessage().contains("invalid or truncated length prefix"), lengthError.getMessage());
        assertEquals(0, budget.used());
    }

    private static byte[] allBytes(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    @Test void valueLayerTimeUsesDefaultWhenNoCurrentValueOrNoReceiveWindow() {
        // 1) No current value: default byte 128 -> 128/256 * 1000 = 500 ms.
        assertEquals(500L, ModernAnimation.valueLayerTime(128, 128, -1, 0.0, false));
        assertEquals(500L, ModernAnimation.valueLayerTime(-1, 128, -1, 0.0, true));
        assertEquals(500L, ModernAnimation.valueLayerTime(256, 128, 192, 25.0, true), "no current value ignores prev/window");
        assertEquals(996L, ModernAnimation.valueLayerTime(-1, 255, -1, 0.0, false), "0xFF/256*1000 truncates to 996");
        assertEquals(144L, ModernAnimation.valueLayerTime(-1, 37, -1, 0.0, true));
        assertEquals(0L, ModernAnimation.valueLayerTime(-1, 0, -1, 0.0, true));

        // 2) Current value present, interpolation disabled or no valid previous byte: current byte only.
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, 64, 25.0, false));
        assertEquals(996L, ModernAnimation.valueLayerTime(255, 128, 0, 50.0, false));
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, -1, 25.0, true), "no previous buffer");
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, 256, 25.0, true), "previous byte outside unsigned range");
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, -128, 25.0, true), "previous byte must not be sign-extended");
        assertEquals(0L, ModernAnimation.valueLayerTime(0, 255, -1, 0.0, true), "0x00 stays 0, never default");
        assertEquals(0L, ModernAnimation.valueLayerTime(0, 255, 255, 0.0, false), "non-interpolated 0x00 stays 0");

        // 3) Interpolation window: prev 64 (0.25), current 192 (0.75), elapsed 25 -> t=0.5 -> 0.5 -> 500 ms.
        assertEquals(500L, ModernAnimation.valueLayerTime(192, 128, 64, 25.0, true));
        assertEquals(996L, ModernAnimation.valueLayerTime(0, 255, 255, 0.0, true), "at t=0 the previous byte is still shown");
        assertEquals(375L, ModernAnimation.valueLayerTime(192, 128, 64, 12.5, true), "t=0.25 -> 0.375 -> 375 ms");
        assertEquals(625L, ModernAnimation.valueLayerTime(192, 128, 64, 37.5, true), "t=0.75 -> 0.625 -> 625 ms");
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, 192, 12.5, true), "equal prev/current stays at current");
        // Inclusive boundary: lastGestureReceiveTime + 50 >= time still interpolates.
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, 64, 50.0, true));
        assertEquals(250L, ModernAnimation.valueLayerTime(64, 192, 64, 50.0, true), "at 50ms the current value (whole byte) is reached (t=1)");
        assertEquals(500L, ModernAnimation.valueLayerTime(64, 192, 192, 25.0, true), "prev 192 -> cur 64 over 25ms crosses to 0.5");

        // 4) Outside the 50ms window: no extrapolation, current value only.
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, 64, 51.0, true));
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, 64, 100.0, true));
        assertEquals(750L, ModernAnimation.valueLayerTime(192, 128, 64, Double.NaN, true));
        assertEquals(500L, ModernAnimation.valueLayerTime(128, 255, 0, 51.0, true), "expired window uses the current byte, not default or prev");

        // Truncating cast to long, as upstream `(long) (val * 1000)`.
        assertEquals(1L, ModernAnimation.valueLayerTime(1, 255, 0, 25.0, true), "midpoint 1/512 * 1000 = 1.953 -> 1");
        assertEquals(3L, ModernAnimation.valueLayerTime(-1, 1, 0, 25.0, true), "default 1/256 * 1000 = 3.906 -> 3");
        // With a real parsed registry, the default table feeds the no-current-value path.
        int[] sync = syncTable();
        var registry = new ModernAnimation.Registry(List.of(), List.of(), new int[0], 0, 0, "", sync, null);
        assertEquals(37, registry.parameterDefault(200));
        assertEquals(144L, ModernAnimation.valueLayerTime(-1, registry.parameterDefault(200), -1, 25.0, true));
        assertEquals(144L, ModernAnimation.valueLayerTime(-1, 37, -1, 25.0, false));
    }
}
