package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** ModernSession behaviour for RenderEffects and named triggers driven by host inputs. */
class ModernSessionEffectsTest {
    private final ResourceBudget budget = new ResourceBudget(16 << 20);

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
        boolean negative = value < 0; long magnitude = Math.abs((long) value);
        int first = (int) (magnitude & 0x3f);
        if (negative) first |= 0x40;
        magnitude >>>= 6;
        if (magnitude != 0) { out.write(first | 0x80); while (magnitude > 0) { int b = (int) (magnitude & 0x7f); magnitude >>>= 7; out.write(magnitude != 0 ? b | 0x80 : b); } }
        else out.write(first);
    }
    private static byte[] block(int tag, byte[] body) throws IOException {
        var out = new ByteArrayOutputStream();
        out.write(tag); varint(out, body.length); out.write(body);
        return out.toByteArray();
    }
    private static void effect(ByteArrayOutputStream main, int ordinal, byte[] body) throws IOException {
        var out = new ByteArrayOutputStream(); out.write(ordinal); out.write(body);
        main.write(block(8, out.toByteArray()));
    }
    private static void cube(ByteArrayOutputStream main) throws IOException {
        main.write(21); main.write(24);
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
    }
    private static byte[] model(byte[] inner) throws IOException {
        var main = new ByteArrayOutputStream();
        cube(main);
        main.write(inner);
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }
    private static byte[] modelWithAnimations(byte[] stream) throws IOException {
        var main = new ByteArrayOutputStream();
        cube(main);
        main.write(23); varint(main, stream.length); main.write(stream);
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    @Test void renderEffectsGlowHideAndColorApplyToTheCubeBone() throws Exception {
        var inner = new ByteArrayOutputStream();
        var glow = new ByteArrayOutputStream(); varint(glow, 10);
        effect(inner, 0, glow.toByteArray());
        var color = new ByteArrayOutputStream(); varint(color, 10); color.write(0x12); color.write(0x34); color.write(0x56);
        effect(inner, 3, color.toByteArray());
        var hide = new ByteArrayOutputStream(); varint(hide, 10);
        effect(inner, 2, hide.toByteArray());
        byte[] bytes = model(inner.toByteArray());
        var source = new ModelSource("binary", new ResourceKey("fx.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            int bone = asset.document().skeleton().names().indexOf("cube/0");
            assertTrue(bone >= 0);
            try (var session = new ModernSession(asset, budget)) {
                var pose = session.sample(0, 0, Map.of(), token).pose();
                assertEquals(15, pose.glowAt(bone));
                assertTrue(pose.ownHidden()[bone], "HIDE effect hides the bone in the authored pose");
                assertEquals(0xff563412, pose.colorAt(bone), "RGB 0x123456 as 0xAABBGGRR");
            }
        }
        assertEquals(0, budget.used());
    }

    @Test void layerTriggerPlaysOnlyWhenItsParameterMatches() throws Exception {
        var inner = new ByteArrayOutputStream();
        inner.write(block(2, new byte[0]));                    // NEW_TRIGGER id 0
        // INIT_NAMED_TRIGGER: animationType LAYER(3), flags LOOPING(2), value 1, layerControl false
        inner.write(block(4, new byte[]{3, 2, 1}));
        var ab = new ByteArrayOutputStream();
        varint(ab, 0); svarint(ab, 0); varint(ab, 1000);
        inner.write(block(1, ab.toByteArray()));               // NEW_ANIM trigger 0, duration 1000
        var cc = new ByteArrayOutputStream();
        varint(cc, 1); varint(cc, 12); cc.write(0); varint(cc, 10);
        inner.write(block(9, cc.toByteArray()));
        var ff = new ByteArrayOutputStream();
        ff.write(4); varint(ff, 2); varint(ff, 1); varint(ff, 0); svarint(ff, 682); svarint(ff, 1364);
        inner.write(block(7, ff.toByteArray()));               // NO_INTERPOLATE posX [1,2]
        byte[] bytes = modelWithAnimations(inner.toByteArray());
        var source = new ModelSource("binary", new ResourceKey("layer.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            int bone = asset.document().skeleton().names().indexOf("cube/0");
            try (var session = new ModernSession(asset, budget)) {
                var off = session.sample(0, 0, Map.of("layer.0", 0d), token).pose();
                assertEquals(0f, off.translationAt(bone, 0), 1e-5, "parameter mismatch leaves the bind pose");
                var on = session.sample(1, 0, Map.of("layer.0", 1d), token).pose();
                assertEquals(-1f / 16, on.translationAt(bone, 0), 1e-5, "matching layer plays the animation");
            }
        }
        assertEquals(0, budget.used());
    }
}
