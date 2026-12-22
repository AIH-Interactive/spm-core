package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModernRootInfoTest {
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
        boolean negative = value < 0; long magnitude = Math.abs((long) value);
        int first = (int) (magnitude & 0x3f);
        if (negative) first |= 0x40;
        magnitude >>>= 6;
        if (magnitude != 0) { out.write(first | 0x80); while (magnitude > 0) { int b = (int) (magnitude & 0x7f); magnitude >>>= 7; out.write(magnitude != 0 ? b | 0x80 : b); } }
        else out.write(first);
    }
    private static void i16(ByteArrayOutputStream out, int value) {
        out.write((value >> 8) & 255); out.write(value & 255);
    }
    private static void block(ByteArrayOutputStream out, int tag, byte[] body) throws IOException {
        out.write(tag); varint(out, body.length); out.write(body);
    }
    private static byte[] model() throws IOException {
        var main = new ByteArrayOutputStream();
        main.write(21); main.write(24);
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
        // ROOT_INFO: player HEAD, hidden bit set (flags = ROOT_HIDDEN = 1), no transform, no create.
        block(main, 22, new byte[]{1, 0});
        // ROOT_INFO: model ARMOR_HELMET (ordinal 3), flags = ROOT_MODEL|ROOT_TRANSFORM|ROOT_CREATE|ROOT_DISABLE_VANILLA = 4+8+2+16 = 30
        var root = new ByteArrayOutputStream();
        root.write(30); root.write(3);
        // pos: three varVec3 signed values in 1/682 units: 1, -2, 3 pixels → 682, -1364, 2046
        svarint(root, 682); svarint(root, -1364); svarint(root, 2046);
        // rotation: angle u16 = 65535/4 → π/2 on x, 0 y, 65535/2 → π on z
        i16(root, 65535 / 4); i16(root, 0); i16(root, 65535 / 2);
        varint(root, 12);
        block(main, 22, root.toByteArray());
        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    @Test void rootInfoBlocksBecomeNeutralJson() throws Exception {
        byte[] bytes = model();
        var source = new ModelSource("binary", new ResourceKey("root.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()))) {
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-modern", doc.sourceFormat());
            var roots = ((JsonArray) doc.metadata().get("rootInfo")).values();
            assertEquals(2, roots.size());
            var head = (JsonObject) roots.get(0);
            assertEquals("HEAD", ((JsonString) head.get("root")).value());
            assertEquals("PLAYER", ((JsonString) head.get("rootClass")).value());
            assertEquals(true, ((JsonBoolean) head.get("hidden")).value());
            assertEquals(false, head.get("createFrom") != null);
            var helmet = (JsonObject) roots.get(1);
            assertEquals("ARMOR_HELMET", ((JsonString) helmet.get("root")).value());
            assertEquals("ROOT_MODEL", ((JsonString) helmet.get("rootClass")).value());
            assertEquals(false, ((JsonBoolean) helmet.get("hidden")).value());
            assertEquals(true, ((JsonBoolean) helmet.get("disableVanilla")).value());
            var pos = ((JsonArray) helmet.get("pos")).values();
            assertEquals(1.0, ((JsonNumber) pos.get(0)).value(), 1e-9);
            assertEquals(-2.0, ((JsonNumber) pos.get(1)).value(), 1e-9);
            assertEquals(3.0, ((JsonNumber) pos.get(2)).value(), 1e-9);
            var rot = ((JsonArray) helmet.get("rotation")).values();
            assertEquals(Math.PI / 2, ((JsonNumber) rot.get(0)).value(), 1e-4);
            assertEquals(0.0, ((JsonNumber) rot.get(1)).value(), 1e-9);
            assertEquals(Math.PI, ((JsonNumber) rot.get(2)).value(), 1e-4);
            assertEquals(12, ((JsonNumber) helmet.get("createFrom")).value());
        }
        assertEquals(0, budget.used());
    }
}
