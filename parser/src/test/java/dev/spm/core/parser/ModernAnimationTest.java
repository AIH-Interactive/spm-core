package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModernAnimationTest {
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
    private static byte[] animationStream() throws IOException {
        var body = new ByteArrayOutputStream();
        body.write(block(2, new byte[0]));                    // NEW_TRIGGER
        body.write(block(3, new byte[]{1, 0}));               // INIT_BUILTIN_TRIGGER: STANDING, flags 0
        byte[] anim = new byte[0];
        var ab = new ByteArrayOutputStream();
        varint(ab, 0); svarint(ab, 3); varint(ab, 20);    // trigger, priority, duration
        body.write(block(1, ab.toByteArray()));               // NEW_ANIM
        var cc = new ByteArrayOutputStream();
        varint(cc, 1); varint(cc, 12); cc.write(0); varint(cc, 10); // one cube with 12 float channels
        body.write(block(9, cc.toByteArray()));               // CUBES_TO_CHANNELS
        var ff = new ByteArrayOutputStream();
        ff.write(2); varint(ff, 2); varint(ff, 1); varint(ff, 0); svarint(ff, 682); svarint(ff, 1364);
        body.write(block(7, ff.toByteArray()));               // CONSTANT_FRAME_TIME_FLOAT: LINEAR_LOOP, posX [1,2]
        var bb = new ByteArrayOutputStream();
        varint(bb, 3); varint(bb, 1); varint(bb, 12); bb.write(0x05);
        body.write(block(8, bb.toByteArray()));               // CONSTANT_FRAME_TIME_BOOLEAN: visible [true,false,true]
        body.write(block(0, new byte[0]));                    // END
        return body.toByteArray();
    }
    private static byte[] model() throws IOException {
        var main = new ByteArrayOutputStream();
        main.write(21); main.write(24);
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
        byte[] anim = animationStream();
        main.write(23); varint(main, anim.length); main.write(anim);
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    @Test void readsModernAnimationNewBlockIntoMetadata() throws Exception {
        byte[] bytes = model();
        var source = new ModelSource("binary", new ResourceKey("anim.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()))) {
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-modern", doc.sourceFormat());
            assertEquals(36, doc.meshes().get(0).indexCount());
            var animations = (JsonObject) doc.metadata().get("animations");
            assertNotNull(animations, "animation metadata should be decoded");
            var list = ((JsonArray) animations.get("animations")).values();
            assertEquals(1, list.size());
            var an = (JsonObject) list.get(0);
            assertEquals(0, ((JsonNumber) an.get("trigger")).value());
            assertEquals(3, ((JsonNumber) an.get("priority")).value());
            assertEquals(20, ((JsonNumber) an.get("duration")).value());
            var channels = ((JsonArray) an.get("channels")).values();
            assertEquals(13, channels.size());
            var first = (JsonObject) channels.get(0);
            assertEquals("posX", ((JsonString) first.get("name")).value());
            assertEquals("LINEAR_LOOP", ((JsonString) first.get("interpolator")).value());
            assertEquals(1.0, ((JsonNumber) ((JsonArray) first.get("frames")).values().get(0)).value(), 1e-9);
            assertEquals(2.0, ((JsonNumber) ((JsonArray) first.get("frames")).values().get(1)).value(), 1e-9);
            var visible = (JsonObject) channels.get(12);
            assertEquals("visible", ((JsonString) visible.get("name")).value());
            assertEquals(true, ((JsonBoolean) ((JsonArray) visible.get("frames")).values().get(0)).value());
            assertEquals(false, ((JsonBoolean) ((JsonArray) visible.get("frames")).values().get(1)).value());
            assertEquals(true, ((JsonBoolean) ((JsonArray) visible.get("frames")).values().get(2)).value());
            var triggers = ((JsonArray) animations.get("triggers")).values();
            assertEquals(1, triggers.size());
            var trigger = (JsonObject) triggers.get(0);
            assertEquals("builtin", ((JsonString) trigger.get("kind")).value());
            assertEquals("STANDING", ((JsonString) trigger.get("pose")).value());
            assertEquals("POSE", ((JsonString) trigger.get("animationType")).value());
        }
        assertEquals(0, budget.used());
    }
}
