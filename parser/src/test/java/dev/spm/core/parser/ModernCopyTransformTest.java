package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** COPY_TRANSFORM render effects applied after the animation pass (position, rotation, scale, visibility, colour). */
class ModernCopyTransformTest {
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
    private static void v2cubes(ByteArrayOutputStream main) throws IOException {
        var c = new ByteArrayOutputStream();
        varint(c, 3);
        for (int i = 0; i < 3; i++) {
            // flags 1 (HAS_MESH, no texture → rgb 3 bytes zero), parent 3 (head), pos 0 (3 varints),
            // rotation 0 (3 big-endian shorts = 6 bytes), size 2×2×2px (3 varints), offset 0 (3 varints), rgb 0.
            c.write(1); varint(c, 3);
            for (int k = 0; k < 3; k++) svarint(c, 0);
            for (int k = 0; k < 6; k++) c.write(0);
            for (int k = 0; k < 3; k++) svarint(c, 1364);
            for (int k = 0; k < 3; k++) svarint(c, 0);
            c.write(0); c.write(0); c.write(0);
        }
        byte[] body = c.toByteArray(); main.write(21); varint(main, body.length); main.write(body);
    }
    private static void copyEffect(ByteArrayOutputStream main, int from, int to, int mask, float multiply) throws IOException {
        var out = new ByteArrayOutputStream(); out.write(14); varint(out, from); varint(out, to); varint(out, mask);
        if ((mask & (1 << 14)) != 0) {
            int bits = Float.floatToIntBits(multiply);
            out.write(bits & 255); out.write((bits >> 8) & 255); out.write((bits >> 16) & 255); out.write((bits >> 24) & 255);
        }
        main.write(block(8, out.toByteArray()));
    }
    private static byte[] animStream(int cube) throws IOException {
        var s = new ByteArrayOutputStream();
        s.write(block(2, new byte[0]));                     // NEW_TRIGGER
        s.write(block(3, new byte[]{1, 0}));               // STANDING
        var ab = new ByteArrayOutputStream(); varint(ab, 0); svarint(ab, 0); varint(ab, 1000);
        s.write(block(1, ab.toByteArray()));                // NEW_ANIM
        var cc = new ByteArrayOutputStream(); varint(cc, 1); varint(cc, 12); cc.write(0); varint(cc, cube);
        s.write(block(9, cc.toByteArray()));
        var f = new ByteArrayOutputStream(); f.write(4); varint(f, 2); varint(f, 1); varint(f, 0); svarint(f, 2 * 682); svarint(f, 2 * 682);
        s.write(block(7, f.toByteArray()));                 // posX [2,2]
        var b = new ByteArrayOutputStream(); varint(b, 2); varint(b, 1); varint(b, 12); b.write(0);
        s.write(block(8, b.toByteArray()));                 // visible [false,false]
        var r = new ByteArrayOutputStream(); r.write(4); varint(r, 2); varint(r, 1); varint(r, 5); svarint(r, 341); svarint(r, 341);
        s.write(block(7, r.toByteArray()));                 // rotZ [0.5,0.5] rad
        var sc = new ByteArrayOutputStream(); sc.write(4); varint(sc, 2); varint(sc, 1); varint(sc, 9); svarint(sc, 2 * 682); svarint(sc, 2 * 682);
        s.write(block(7, sc.toByteArray()));                // scaleX [2,2]
        var co = new ByteArrayOutputStream(); co.write(4); varint(co, 2); varint(co, 1); varint(co, 6); svarint(co, 200 * 682); svarint(co, 200 * 682);
        s.write(block(7, co.toByteArray()));                // colorR [200,200]
        s.write(block(0, new byte[0]));
        return s.toByteArray();
    }
    private static byte[] model() throws IOException {
        var main = new ByteArrayOutputStream();
        v2cubes(main);
        var color = new ByteArrayOutputStream(); color.write(3); varint(color, 11); color.write(0x12); color.write(0x34); color.write(0x56);
        main.write(block(8, color.toByteArray()));          // COLOR on cube id 11 → canRecolor, rgb 0x123456
        // Copy source cube 11 (bone cube/1) onto target cube 12 (bone cube/2): bits0-2 pos, 3-5 rot, 6-8 scale, 9 visible, 10 colour, multiply 2.
        copyEffect(main, 11, 12, 0x7ff | (1 << 14), 2f);
        main.write(block(23, animStream(11)));
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    @Test void copyTransformMirrorsAnimatedChannelsOntoTargetCube() throws Exception {
        byte[] bytes = model();
        var source = new ModelSource("binary", new ResourceKey("copy.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            var rig = asset.document().skeleton();
            int sourceBone = -1, targetBone = -1;
            for (int i = 0; i < rig.boneCount(); i++) {
                if (rig.names().get(i).equals("cube/1")) sourceBone = i;
                if (rig.names().get(i).equals("cube/2")) targetBone = i;
            }
            assertTrue(sourceBone >= 0 && targetBone >= 0, "cube bones present: " + rig.names());
            try (var session = new ModernSession(asset, budget)) {
                var pose = session.sample(0, 0, Map.of(), token).pose();
                assertEquals(-2f / 16, pose.translationAt(sourceBone, 0), 1e-5, "animated posX on source");
                assertEquals(-4f / 16, pose.translationAt(targetBone, 0), 1e-5, "copied posX ×2 (4 pixels → -4/16 blocks)");
                assertEquals(0f, pose.translationAt(targetBone, 1), 1e-5);
                assertEquals(0.5f, pose.rotationAt(sourceBone, 2), 1e-5, "animated rotZ on source");
                assertEquals(1.0f, pose.rotationAt(targetBone, 2), 1e-5, "copied rotZ ×2");
                assertEquals(2f, pose.scaleAt(sourceBone, 0), 1e-5);
                assertEquals(4f, pose.scaleAt(targetBone, 0), 1e-5, "copied scaleX ×2");
                assertTrue(pose.ownHidden()[targetBone], "visibility copied from the animated source cube");
                assertEquals(0xff0000c8, pose.colorAt(sourceBone), "animated colorR (200) on source");
                assertEquals(pose.colorAt(sourceBone), pose.colorAt(targetBone), "colour copied from the recoloured source");
            }
        }
        assertEquals(0, budget.used());
    }
}
