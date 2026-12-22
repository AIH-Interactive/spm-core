package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModernEffectsTest {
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
    private static void block(ByteArrayOutputStream out, int tag, byte[] body) throws IOException {
        out.write(tag); varint(out, body.length); out.write(body);
    }
    private static void i16(ByteArrayOutputStream out, int value) {
        out.write((value >> 8) & 255); out.write(value & 255);
    }
    private static byte[] model() throws IOException {
        var main = new ByteArrayOutputStream();
        // One V2 cube: head root with mesh, 2x2x2 (HAS_MESH|HAS_TEXTURE|MC_SCALED = 1|2|32 = 35 → base flags 1 since texture skipped?)
        // flags=1 (mesh, no texture): rgb three zero bytes. Use the same 24-byte cube as ModernContainerTest (flags 1, parent 3).
        main.write(21); main.write(24);
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
        // GLOW id 10
        var glow = new ByteArrayOutputStream(); glow.write(0); varint(glow, 10);
        block(main, 8, glow.toByteArray());
        // COLOR id 10 rgb 0x123456
        var color = new ByteArrayOutputStream(); color.write(3); varint(color, 10); color.write(0x12); color.write(0x34); color.write(0x56);
        block(main, 8, color.toByteArray());
        // HIDE id 10
        var hide = new ByteArrayOutputStream(); hide.write(2); varint(hide, 10);
        block(main, 8, hide.toByteArray());
        // PER_FACE_UV id 10, mask UP only (bit0=1), sx=1,sy=2,ex=3,ey=4,rot=0
        var uv = new ByteArrayOutputStream(); uv.write(5); varint(uv, 10); uv.write(1); uv.write(1); uv.write(2); uv.write(3); uv.write(4); uv.write(0);
        block(main, 8, uv.toByteArray());
        // COPY_TRANSFORM 10→10, copy bits 0 and 14, multiply 1.5f
        var copy = new ByteArrayOutputStream(); copy.write(14); varint(copy, 10); varint(copy, 10); varint(copy, 1 | (1 << 14));
        int bits = Float.floatToIntBits(1.5f);
        copy.write(bits & 255); copy.write((bits >> 8) & 255); copy.write((bits >> 16) & 255); copy.write((bits >> 24) & 255);
        block(main, 8, copy.toByteArray());
        // MODEL_SCALE: pos (1,2,4)px → 1/682 etc; rotation (0,0, 65535/4?) ; scale (1,1,1) → 682 each
        var ms = new ByteArrayOutputStream(); ms.write(12);
        i16(ms, 682); i16(ms, 1364); i16(ms, 2728);
        i16(ms, 0); i16(ms, 0); i16(ms, 0);
        i16(ms, 682); i16(ms, 682); i16(ms, 682);
        block(main, 8, ms.toByteArray());
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    @Test void decodesRenderEffectInstructionsAndAppliesSimpleGeometryEffects() throws Exception {
        byte[] bytes = model();
        var source = new ModelSource("binary", new ResourceKey("fx.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()))) {
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-modern", doc.sourceFormat());
            assertEquals(36, doc.meshes().get(0).indexCount());
            // HIDE effect hides the cube's bone; glow is carried per effect.
            assertTrue(doc.bindPose().ownHidden()[doc.skeleton().boneCount() - 1]);
            var effects = ((JsonArray) ((JsonObject) doc.metadata().get("renderEffects")).get("effects")).values();
            assertEquals(6, effects.size());
            var glow = (JsonObject) effects.get(0);
            assertEquals("GLOW", ((JsonString) glow.get("type")).value());
            assertEquals(10, ((JsonNumber) glow.get("id")).value());
            var colour = (JsonObject) effects.get(1);
            assertEquals("COLOR", ((JsonString) colour.get("type")).value());
            assertEquals(0x123456, ((JsonNumber) colour.get("rgb")).value());
            var hide = (JsonObject) effects.get(2);
            assertEquals("HIDE", ((JsonString) hide.get("type")).value());
            var uv = (JsonObject) effects.get(3);
            assertEquals("PER_FACE_UV", ((JsonString) uv.get("type")).value());
            var faces = (JsonObject) uv.get("faces");
            var up = (JsonObject) faces.get("up");
            assertEquals(1, ((JsonNumber) up.get("sx")).value());
            assertEquals(4, ((JsonNumber) up.get("ey")).value());
            assertEquals(null, faces.get("down"));
            var copy = (JsonObject) effects.get(4);
            assertEquals("COPY_TRANSFORM", ((JsonString) copy.get("type")).value());
            assertEquals(10, ((JsonNumber) copy.get("from")).value());
            assertEquals(16385, ((JsonNumber) copy.get("copy")).value());
            assertEquals(1.5, ((JsonNumber) copy.get("multiply")).value(), 1e-6);
            var scale = (JsonObject) effects.get(5);
            assertEquals("MODEL_SCALE", ((JsonString) scale.get("type")).value());
            assertEquals(1.0, ((JsonNumber) ((JsonArray) scale.get("pos")).values().get(0)).value(), 1e-9);
            assertEquals(4.0, ((JsonNumber) ((JsonArray) scale.get("pos")).values().get(2)).value(), 1e-9);
            assertEquals(0.0, ((JsonNumber) ((JsonArray) scale.get("rotation")).values().get(0)).value(), 1e-9);
            assertEquals(1.0, ((JsonNumber) ((JsonArray) scale.get("scale")).values().get(1)).value(), 1e-9);
        }
        assertEquals(0, budget.used());
    }
}
