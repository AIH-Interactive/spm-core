package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ModernSession layer-trigger behaviour: LAYER falls back to the decoded PARAMETERS default table
 * and VALUE_LAYER maps its parameter byte to animation time through the shared valueLayerTime helper.
 */
class ModernSessionLayerAndDefaultsTest {
    private final ResourceBudget budget = new ResourceBudget(16 << 20);
    private static final ResourceBudget helperBudget = new ResourceBudget(16 << 20);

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
    private static byte[] model(byte[] stream) throws IOException {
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
    /** One named trigger (type ordinal: 3 LAYER, 4 VALUE_LAYER; flags LOOPING=2), value flagsByte, NO_INTERPOLATE posX [1,2]px. */
    private static byte[] layerStream(int animationType, int value, byte[] parameterBlock) throws IOException {
        var inner = new ByteArrayOutputStream();
        inner.write(block(2, new byte[0]));                     // NEW_TRIGGER id 0
        inner.write(block(4, new byte[]{(byte) animationType, 2, (byte) value})); // INIT_NAMED_TRIGGER
        var ab = new ByteArrayOutputStream();
        varint(ab, 0); svarint(ab, 0); varint(ab, 1000);
        inner.write(block(1, ab.toByteArray()));               // NEW_ANIM trigger 0 duration 1000ms
        var cc = new ByteArrayOutputStream();
        varint(cc, 1); varint(cc, 12); cc.write(0); varint(cc, 10);
        inner.write(block(9, cc.toByteArray()));
        var ff = new ByteArrayOutputStream();
        ff.write(4); varint(ff, 2); varint(ff, 1); varint(ff, 0); svarint(ff, 682); svarint(ff, 1364);
        inner.write(block(7, ff.toByteArray()));               // NO_INTERPOLATE posX [1,2]px
        if (parameterBlock != null) inner.write(parameterBlock);
        inner.write(block(0, new byte[0]));
        return inner.toByteArray();
    }
    private static byte[] parameters(int[] sync, int[] local) throws IOException {
        var body = new ByteArrayOutputStream();
        varint(body, sync.length); for (int v : sync) body.write(v);
        varint(body, local.length); for (int v : local) body.write(v);
        return block(12, body.toByteArray());
    }
    private static float samplePosX(byte[] bytes, long tick, Map<String, Double> inputs) throws Exception {
        var source = new ModelSource("binary", new ResourceKey("layer.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), helperBudget, token))) {
            var asset = result.models().get(0).asset();
            int bone = asset.document().skeleton().names().indexOf("cube/0");
            try (var session = new ModernSession(asset, helperBudget)) {
                var pose = session.sample(tick, 0, inputs, token).pose();
                return pose.translationAt(bone, 0);
            }
        }
    }

    @Test void layerTriggerFallsBackToDecodedDefaultByte() throws Exception {
        byte[] bytes = model(layerStream(3, 7, parameters(new int[]{7, 0}, new int[0])));
        var token = new CancellationToken();
        var source = new ModelSource("binary", new ResourceKey("layer.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            int bone = asset.document().skeleton().names().indexOf("cube/0");
            try (var session = new ModernSession(asset, budget)) {
                // No layer input -> upstream LayerTrigger uses the default parameter byte (7).
                var implicitDefault = session.sample(0, 0, Map.of(), token).pose();
                assertEquals(-1f / 16, implicitDefault.translationAt(bone, 0), 1e-5,
                        "LAYER value 7 matches the decoded default byte 7");
                var explicitOther = session.sample(1, 0, Map.of("layer.0", 3d), token).pose();
                assertEquals(0f, explicitOther.translationAt(bone, 0), 1e-5,
                        "explicit layer byte 3 does not match value 7");
            }
        }
        assertEquals(0, budget.used());
    }

    @Test void valueLayerByteMapsToAnimationTime() throws Exception {
        byte[] bytes = model(layerStream(4, 0, parameters(new int[]{64, 0}, new int[0])));
        // 64/256*1000 = 250ms into a 1000ms animation with NO_INTERPOLATE frames [1,2]: step 0.25 -> index 0 (1px).
        assertEquals(-1f / 16, samplePosX(bytes, 0, Map.of()), 1e-5);
        assertEquals(-2f / 16, samplePosX(bytes, 3, Map.of("layer.0", 128d)), 1e-5,
                "128 -> 500ms -> step 0.5 -> NO_INTERPOLATE frame index floor(0.5*2)=1 -> 2px");
        assertEquals(-1f / 16, samplePosX(bytes, 4, Map.of("layer.0", 0d)), 1e-5);
    }
}
