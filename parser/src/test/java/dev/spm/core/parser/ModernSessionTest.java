package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModernSessionTest {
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
    private static byte[] animationStream() throws IOException {
        var body = new ByteArrayOutputStream();
        body.write(block(2, new byte[0]));                    // NEW_TRIGGER
        body.write(block(3, new byte[]{1, 0}));               // INIT_BUILTIN_TRIGGER: STANDING
        var ab = new ByteArrayOutputStream();
        varint(ab, 0); svarint(ab, 0); varint(ab, 1000);    // trigger, priority, duration ms
        body.write(block(1, ab.toByteArray()));               // NEW_ANIM
        var cc = new ByteArrayOutputStream();
        varint(cc, 1); varint(cc, 12); cc.write(0); varint(cc, 10); // one cube id 10, 12 float channels
        body.write(block(9, cc.toByteArray()));               // CUBES_TO_CHANNELS
        var ff = new ByteArrayOutputStream();
        ff.write(2); varint(ff, 2); varint(ff, 1); varint(ff, 0); svarint(ff, 682); svarint(ff, 1364);
        body.write(block(7, ff.toByteArray()));               // LINEAR_LOOP posX [1,2]
        var bb = new ByteArrayOutputStream();
        varint(bb, 2); varint(bb, 1); varint(bb, 12); bb.write(0x01);
        body.write(block(8, bb.toByteArray()));               // bool visible [true,false]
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

    @Test void standingAnimationDrivesTranslationAndVisibility() throws Exception {
        byte[] bytes = model();
        var source = new ModelSource("binary", new ResourceKey("anim.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            assertEquals("cpm-modern", asset.document().sourceFormat());
            assertEquals(2, asset.document().skeleton().boneCount());
            int bone = asset.document().skeleton().names().indexOf("cube/0");
            assertTrue(bone >= 0, "cube/0 bone should exist");
            try (var session = new ModernSession(asset, budget)) {
                assertEquals(2, session.boneCount());
                var atStart = session.sample(0, 0, Map.of(), token).pose();
                // posX = 1 pixel → Core local X = -1/16 blocks; visible[0] = true.
                assertEquals(-1f / 16, atStart.translationAt(bone, 0), 1e-5);
                assertFalse(atStart.ownHidden()[bone]);
                var atHalf = session.sample(10, 0, Map.of(), token).pose();
                assertEquals(-2f / 16, atHalf.translationAt(bone, 0), 1e-5);
                assertTrue(atHalf.ownHidden()[bone], "visible[1] = false hides the cube");
                // A different pose without animation keeps the authored bind pose.
                var standing = session.sample(20, 0, Map.of("sleeping", 1d), token).pose();
                assertEquals(0f, standing.translationAt(bone, 0), 1e-5);
                assertFalse(standing.ownHidden()[bone]);
            }
        }
        assertEquals(0, budget.used());
    }
}
