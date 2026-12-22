package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Staged Modern animations: SETUP runs once, PLAY loops, mustFinish PLAY holds until finished, then FINISH. */
class ModernSessionStageTest {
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
    private static byte[] animation(int trigger, int priority, int duration, int posX0, int posX1) throws IOException {
        var stream = new ByteArrayOutputStream();
        stream.write(block(2, new byte[0]));                 // NEW_TRIGGER
        var ab = new ByteArrayOutputStream();
        varint(ab, trigger); svarint(ab, priority); varint(ab, duration);
        stream.write(block(1, ab.toByteArray()));            // NEW_ANIM
        var cc = new ByteArrayOutputStream();
        varint(cc, 1); varint(cc, 12); cc.write(0); varint(cc, 10);
        stream.write(block(9, cc.toByteArray()));            // CUBES_TO_CHANNELS: cube 10
        var ff = new ByteArrayOutputStream();
        ff.write(4); varint(ff, 2); varint(ff, 1); varint(ff, 0); svarint(ff, posX0); svarint(ff, posX1);
        stream.write(block(7, ff.toByteArray()));            // NO_INTERPOLATE posX [posX0/682, posX1/682]
        return stream.toByteArray();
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

    @Test void setupPlayFinishStagesFollowTheTriggeredGroup() throws Exception {
        var stream = new ByteArrayOutputStream();
        // Trigger 0: builtin STANDING, main staged trigger id 0.
        stream.write(block(2, new byte[0]));
        stream.write(block(3, new byte[]{1, 0}));
        // Trigger 1: SETUP (stage 0) for staging group 0; mustFinish false.
        stream.write(block(2, new byte[0]));
        stream.write(block(6, new byte[]{0, 0, 0}));
        // Trigger 2: PLAY (stage 1) for staging group 0; mustFinish bit16 set.
        stream.write(block(2, new byte[0]));
        stream.write(block(6, new byte[]{1, 0, 16}));
        // Trigger 3: FINISH (stage 2) for staging group 0.
        stream.write(block(2, new byte[0]));
        stream.write(block(6, new byte[]{2, 0, 0}));
        // Animations for trigger ids 0 (no channels, never applied), 1 SETUP posX [0,0], 2 PLAY posX [10,20], 3 FINISH posX [30,30].
        stream.write(animation(0, 0, 100, 0, 0));
        stream.write(animation(1, 5, 100, 0, 0));
        stream.write(animation(2, 1, 200, 10 * 682, 20 * 682));
        stream.write(animation(3, 2, 100, 30 * 682, 30 * 682));
        stream.write(block(13, new byte[]{0}));               // INIT_STAGED_ANIM: staged list index 0 -> trigger id 0
        stream.write(block(0, new byte[0]));                  // END
        byte[] bytes = model(stream.toByteArray());
        var source = new ModelSource("binary", new ResourceKey("stage.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            int bone = asset.document().skeleton().names().indexOf("cube/0");
            try (var session = new ModernSession(asset, budget)) {
                // tick 0 → millis 0: SETUP active (posX 0); PLAY not yet started.
                var setup = session.sample(0, 0, Map.of(), token).pose();
                assertEquals(0f, setup.translationAt(bone, 0), 1e-5, "SETUP frame");
                // tick 2 → 100ms: SETUP elapsed (duration 100) → PLAY begins at 0ms → posX 10px = -10/16.
                var play = session.sample(2, 0, Map.of(), token).pose();
                assertEquals(-10f / 16, play.translationAt(bone, 0), 1e-5, "PLAY first frame");
                // tick 4 → 200ms: PLAY elapsed 100ms → second frame of [10,20] → -20/16.
                var playLate = session.sample(4, 0, Map.of(), token).pose();
                assertEquals(-20f / 16, playLate.translationAt(bone, 0), 1e-5, "PLAY second frame");
                // tick 6 → 300ms: PLAY elapsed 200ms, mustFinish duration 200 elapsed → FINISH at 0ms → posX 30px = -30/16.
                var finish = session.sample(6, 0, Map.of(), token).pose();
                assertEquals(-30f / 16, finish.translationAt(bone, 0), 1e-5, "FINISH first frame");
                // tick 8 → 400ms: FINISH elapsed 100ms ≥ duration 100 → group ended → bind pose (0).
                var ended = session.sample(8, 0, Map.of(), token).pose();
                assertEquals(0f, ended.translationAt(bone, 0), 1e-5, "after FINISH completes the group is removed");
            }
        }
        assertEquals(0, budget.used());
    }
}
