package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Fidelity tests for ModernSession's stateful AnimationHandler/StagedAnimation port: per-entry
 * SETUP completion, mustFinish PLAY retention through a running period, FINISH single-shot
 * delivery, non-loop ordinary playback, stageId slot matching, and idempotent replay at one
 * (tick, partial). Every animation drives rotX on cube 10 (cube/0 bone rotation X, radians),
 * NO_INTERPOLATE [a,b]: step below 0.5 picks a, step in [0.5,1) picks b. Frames are encoded as
 * (int) round(radians * 682) and decoded directly without the translation sign flip.
 */
class ModernSessionStagedFidelityTest {
    private final ResourceBudget budget = new ResourceBudget(16 << 20);
    private static final double EPS = 3e-3;

    // ---- ANIMATION_NEW synthetic encoder ----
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
    private static byte[] stagedEntry(int mainTriggerId) throws IOException {
        var b = new ByteArrayOutputStream(); varint(b, mainTriggerId);
        return block(13, b.toByteArray());
    }
    /** NEW_ANIM + channels for rotX NO_INTERPOLATE on cube 10 with two frames [rad0, rad1]. */
    private static void rotAnimation(ByteArrayOutputStream stream, int trigger, int priority, int duration, double rad0, double rad1) throws IOException {
        var ab = new ByteArrayOutputStream();
        varint(ab, trigger); svarint(ab, priority); varint(ab, duration);
        stream.write(block(1, ab.toByteArray()));
        var cc = new ByteArrayOutputStream();
        varint(cc, 1); varint(cc, 12); cc.write(0); varint(cc, 10);
        stream.write(block(9, cc.toByteArray()));
        var ff = new ByteArrayOutputStream();
        ff.write(4); varint(ff, 2); varint(ff, 1); varint(ff, 3); // NO_INTERPOLATE, rotX channel id 3
        svarint(ff, (int) Math.round(rad0 * 682.0)); svarint(ff, (int) Math.round(rad1 * 682.0));
        stream.write(block(7, ff.toByteArray()));
    }
    /** Main trigger: named GESTURE (type 2), flags LOOPING (2), value 1: requested iff gesture == 1. */
    private static void gestureMain(ByteArrayOutputStream s) throws IOException {
        s.write(block(2, new byte[0]));
        s.write(block(4, new byte[]{2, 2, 1}));
    }
    /** INIT_STAGED_TRIGGER: stage ordinal (0 SETUP, 1 PLAY, 2 FINISH), stagingID unsigned varint, flags (mustFinish = 16). */
    private static void stageTrigger(ByteArrayOutputStream s, int stage, int slot, int flags) throws IOException {
        s.write(block(2, new byte[0]));
        var b = new ByteArrayOutputStream(); b.write(stage); varint(b, slot); b.write(flags);
        s.write(block(6, b.toByteArray()));
    }
    private static void endStream(ByteArrayOutputStream s, int... stagedMains) throws IOException {
        for (int id : stagedMains) s.write(stagedEntry(id));
        s.write(block(0, new byte[0]));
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

    private record Session(ModernSession session, CancellationToken token, int bone) {
        float at(long tick, double partial) { return rot(tick, partial, false); }
        float off(long tick, double partial) { return rot(tick, partial, true); }
        private float rot(long tick, double partial, boolean inactive) {
            Map<String,Double> inputs = inactive ? Map.of() : Map.of("gesture", 1d);
            return session.sample(tick, partial, inputs, token).pose().rotationAt(bone, 0);
        }
    }
    private void withSession(byte[] bytes, java.util.function.Consumer<Session> body) throws Exception {
        var source = new ModelSource("binary", new ResourceKey("staged-fidelity.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            int bone = asset.document().skeleton().names().indexOf("cube/0");
            assertTrue(bone >= 0);
            try (var session = new ModernSession(asset, budget)) {
                body.accept(new Session(session, token, bone));
            }
        } finally {
            assertEquals(0, budget.used(), "budget after staged test");
        }
    }
    private static void check(Session s, double expected, long tick, double partial, String what) {
        assertEquals(expected, s.at(tick, partial), EPS, what + " @" + tick + "+" + partial);
    }
    private static void checkOff(Session s, double expected, long tick, double partial, String what) {
        assertEquals(expected, s.off(tick, partial), EPS, what + " @off " + tick + "+" + partial);
    }
    private static void checkBind(Session s, long tick, double partial, String what) {
        assertEquals(0.0, s.at(tick, partial), EPS, what + " @" + tick + "+" + partial);
    }

    /**
     * SETUP trigger 1: 40ms [0.10,0.20] priority 7. SETUP trigger 2: 100ms [0.30,0.40] priority 6.
     * PLAY trigger 3: mustFinish, 200ms [0.50,0.60] priority 1. FINISH trigger 4: 50ms [0.70,0.80] priority 2.
     */
    private static byte[] longestSetupFixture() throws IOException {
        var s = new ByteArrayOutputStream();
        gestureMain(s);                    // trigger 0: main
        stageTrigger(s, 0, 0, 0);          // trigger 1: SETUP short
        stageTrigger(s, 0, 0, 0);          // trigger 2: SETUP long
        stageTrigger(s, 1, 0, 16);         // trigger 3: PLAY mustFinish
        stageTrigger(s, 2, 0, 0);          // trigger 4: FINISH
        rotAnimation(s, 1, 7, 40, 0.10, 0.20);
        rotAnimation(s, 2, 6, 100, 0.30, 0.40);
        rotAnimation(s, 3, 1, 200, 0.50, 0.60);
        rotAnimation(s, 4, 2, 50, 0.70, 0.80);
        endStream(s, 0);
        return model(s.toByteArray());
    }

    @Test void setupWaitsForLongestEntryThenPlayStartsOnTurn() throws Exception {
        withSession(longestSetupFixture(), ss -> {
            check(ss, 0.10, 0, 0.0, "0ms: both SETUP entries running; short has higher priority so wins");
            check(ss, 0.30, 0, 0.9, "45ms: short SETUP (40ms) finished without write; long still in first half");
            check(ss, 0.40, 1, 0.0, "50ms: long SETUP elapsed 50/100 -> second frame");
            check(ss, 0.40, 1, 0.2, "60ms: long SETUP still active");
            check(ss, 0.40, 1, 0.6, "80ms: long SETUP still active");
            check(ss, 0.40, 1, 0.9, "95ms: long SETUP still active");
            check(ss, 0.50, 2, 0.0, "100ms: long SETUP completes, turn enters PLAY and animates it at elapsed 0");
            check(ss, 0.50, 2, 0.2, "110ms: PLAY elapsed 10/200 -> first frame");
            check(ss, 0.50, 2, 0.8, "140ms: PLAY elapsed 40/200 -> first frame");
            check(ss, 0.50, 3, 0.0, "150ms: PLAY elapsed 50/200 -> still first frame");
            check(ss, 0.50, 3, 0.8, "190ms: PLAY elapsed 90/200 -> first frame");
            check(ss, 0.60, 4, 0.0, "200ms: PLAY elapsed 100/200 -> second frame");
        });
    }

    /** No SETUP: main GESTURE 1; PLAY trigger 1 mustFinish 100ms [0.50,0.60]; FINISH trigger 2 50ms [0.70,0.80]. */
    private static byte[] mustFinishFixture() throws IOException {
        var s = new ByteArrayOutputStream();
        gestureMain(s);
        stageTrigger(s, 1, 0, 16);
        stageTrigger(s, 2, 0, 0);
        rotAnimation(s, 1, 1, 100, 0.50, 0.60);
        rotAnimation(s, 2, 2, 50, 0.70, 0.80);
        endStream(s, 0);
        return model(s.toByteArray());
    }

    @Test void mustFinishPlayHoldsRemainingPeriodAfterTriggerClosesThenFinish() throws Exception {
        withSession(mustFinishFixture(), ss -> {
            check(ss, 0.50, 0, 0.0, "0ms: pre empty -> PLAY starts immediately, first frame");
            check(ss, 0.60, 1, 0.0, "50ms: PLAY second frame");
            checkOff(ss, 0.60, 1, 0.4, "70ms: closed mid-period, mustFinish keeps writing current PLAY");
            checkOff(ss, 0.60, 1, 0.98, "99ms: still current period -> PLAY");
            checkOff(ss, 0.70, 2, 0.0, "100ms: current period completed -> enters FINISH, elapsed 0 first frame");
            checkOff(ss, 0.70, 2, 0.4, "120ms: FINISH elapsed 20/50 -> first frame");
            checkOff(ss, 0.80, 2, 0.6, "130ms: FINISH elapsed 30/50 -> second frame");
            checkOff(ss, 0.80, 2, 0.98, "149ms: FINISH still active");
            checkOff(ss, 0.0, 3, 0.0, "150ms: FINISH duration reached -> no write, bind pose");
            checkOff(ss, 0.0, 3, 0.4, "160ms: released group stays bind");
        });
    }

    /**
     * No mustFinish: main GESTURE 1; PLAY trigger 1 100ms [0.50,0.60]; FINISH trigger 2 50ms [0.70,0.80].
     */
    private static byte[] noMustFixture() throws IOException {
        var s = new ByteArrayOutputStream();
        gestureMain(s);
        stageTrigger(s, 1, 0, 0);
        stageTrigger(s, 2, 0, 0);
        rotAnimation(s, 1, 1, 100, 0.50, 0.60);
        rotAnimation(s, 2, 2, 50, 0.70, 0.80);
        endStream(s, 0);
        return model(s.toByteArray());
    }

    @Test void nonMustPlayStopsWhenTriggerClosesAndFinishRunsOnce() throws Exception {
        withSession(noMustFixture(), ss -> {
            check(ss, 0.50, 0, 0.0, "0ms: PLAY elapsed 0");
            check(ss, 0.50, 0, 0.6, "30ms: PLAY first frame");
            check(ss, 0.60, 1, 0.0, "50ms: PLAY second frame");
            check(ss, 0.60, 1, 0.6, "80ms: PLAY still looping while trigger requested");
            checkOff(ss, 0.70, 1, 0.8, "90ms: closed -> stops PLAY immediately, FINISH starts same frame at elapsed 0");
            checkOff(ss, 0.70, 1, 0.98, "99ms: FINISH elapsed 9/50 -> first frame");
            checkOff(ss, 0.70, 2, 0.0, "100ms: FINISH elapsed 10/50 -> first frame, not modulo PLAY");
            checkOff(ss, 0.70, 2, 0.2, "110ms: FINISH elapsed 20/50 -> first frame");
            checkOff(ss, 0.80, 2, 0.4, "120ms: FINISH elapsed 30/50 -> second frame");
            checkOff(ss, 0.0, 2, 0.8, "140ms: FINISH duration 50 reached -> no write, bind");
            checkOff(ss, 0.0, 2, 0.82, "141ms: released group stays bind");
        });
    }

    /** Ordinary non-loop GESTURE trigger 0 value 1 flags 0 (no LOOPING), 100ms [0.30,0.40]. */
    private static byte[] nonLoopFixture() throws IOException {
        var s = new ByteArrayOutputStream();
        s.write(block(2, new byte[0]));
        s.write(block(4, new byte[]{2, 0, 1}));
        rotAnimation(s, 0, 0, 100, 0.30, 0.40);
        endStream(s);
        return model(s.toByteArray());
    }

    @Test void nonLoopOrdinaryAnimationRunsOnePeriodThenHoldsFinishedUntilTriggerLeaves() throws Exception {
        withSession(nonLoopFixture(), ss -> {
            check(ss, 0.30, 0, 0.0, "0ms: newly requested starts at local time 0");
            check(ss, 0.30, 0, 0.6, "30ms: first half first frame");
            check(ss, 0.40, 1, 0.0, "50ms: second half second frame");
            check(ss, 0.40, 1, 0.8, "90ms: second frame");
            check(ss, 0.40, 1, 0.96, "98ms: second frame");
            check(ss, 0.30, 2, 0.0, "100ms: boundary frame writes phase 0 then marks finished");
            check(ss, 0.0, 2, 0.2, "110ms: finished -> no contribution while trigger still requested");
            check(ss, 0.0, 2, 0.8, "140ms: still no restart");
            check(ss, 0.0, 3, 0.0, "150ms: still no restart");
            checkOff(ss, 0.0, 3, 0.4, "170ms: trigger leaves -> removed");
            check(ss, 0.30, 3, 0.5, "175ms: requested again -> new PlayingAnim starts at this time");
            check(ss, 0.30, 3, 0.9, "195ms: elapsed 20/100 -> first frame");
            check(ss, 0.30, 4, 0.0, "200ms: elapsed 25/100 -> first frame");
            check(ss, 0.30, 4, 0.4, "220ms: elapsed 45/100 -> first frame");
            check(ss, 0.40, 4, 0.6, "230ms: elapsed 55/100 -> second frame");
            check(ss, 0.40, 5, 0.0, "250ms: elapsed 75/100 -> second frame");
            check(ss, 0.40, 5, 0.4, "270ms: elapsed 95/100 -> second frame");
            check(ss, 0.30, 5, 0.6, "280ms: elapsed 105 -> boundary writes phase 0, marks finished");
            check(ss, 0.0, 5, 0.8, "290ms: finished, no restart");
        });
    }

    /**
     * Main trigger is id 4 (value 1); staged list slot index fi = 0 points at trigger id 4.
     * Trigger ids: 0 dummy GESTURE value 2; 1 SETUP slot 4 (wrong: main id); 2 PLAY slot 0 mustFinish;
     * 3 FINISH slot 0; 4 main; 5 FINISH slot 4 (wrong: main id).
     */
    private static byte[] slotFixture() throws IOException {
        var s = new ByteArrayOutputStream();
        s.write(block(2, new byte[0]));
        s.write(block(4, new byte[]{2, 2, 2}));        // trigger 0: GESTURE 2 LOOPING, never requested here
        stageTrigger(s, 0, 4, 0);                     // trigger 1: SETUP with main id instead of slot index
        stageTrigger(s, 1, 0, 16);                    // trigger 2: PLAY correct slot 0
        stageTrigger(s, 2, 0, 0);                     // trigger 3: FINISH correct slot 0
        gestureMain(s);                               // trigger 4: main
        stageTrigger(s, 2, 4, 0);                     // trigger 5: FINISH with main id instead of slot index
        rotAnimation(s, 1, 5, 10, 0.90, 0.90);        // wrong SETUP, must be ignored
        rotAnimation(s, 2, 1, 100, 0.20, 0.30);       // correct PLAY
        rotAnimation(s, 3, 2, 50, 0.70, 0.80);        // correct FINISH
        rotAnimation(s, 5, 9, 50, 0.91, 0.91);        // wrong FINISH, must be ignored
        endStream(s, 4);                              // staged[0] -> main trigger id 4
        return model(s.toByteArray());
    }

    @Test void stageMembersMatchStagingSlotIndexNotMainTriggerId() throws Exception {
        withSession(slotFixture(), ss -> {
            check(ss, 0.20, 0, 0.0, "0ms: no valid SETUP -> PLAY correct slot starts immediately, wrong SETUP (.90) ignored");
            check(ss, 0.30, 1, 0.0, "50ms: PLAY elapsed 50/100 -> second frame");
            checkOff(ss, 0.30, 1, 0.4, "70ms: closed mid-period, mustFinish holds PLAY");
            checkOff(ss, 0.30, 1, 0.8, "90ms: still holding PLAY");
            checkOff(ss, 0.70, 2, 0.0, "100ms: PLAY completes -> correct FINISH first frame, wrong FINISH (.91) ignored");
            checkOff(ss, 0.80, 2, 0.6, "130ms: correct FINISH elapsed 30/50 -> second frame");
            checkOff(ss, 0.0, 3, 0.0, "150ms: FINISH completes -> bind, wrong FINISH never plays");
            checkOff(ss, 0.0, 3, 0.02, "151ms: released group stays bind");
        });
    }

    @Test void nonStagedSetupAndFinishAnimationTypesNeverPlay() throws Exception {
        var s = new ByteArrayOutputStream();
        // INIT_NAMED_TRIGGER animationType ordinal 5 = SETUP, flags LOOPING(2), value 0.
        s.write(block(2, new byte[0]));
        s.write(block(4, new byte[]{5, 2, 0}));
        rotAnimation(s, 0, 5, 100, 0.33, 0.44);
        // INIT_NAMED_TRIGGER animationType ordinal 6 = FINISH.
        s.write(block(2, new byte[0]));
        s.write(block(4, new byte[]{6, 2, 0}));
        rotAnimation(s, 1, 5, 100, 0.55, 0.66);
        endStream(s);
        withSession(model(s.toByteArray()), ss -> {
            for (long tick = 0; tick <= 4; tick++) checkBind(ss, tick, 0.0, "SETUP/FINISH without a staged group are dropped");
        });
    }

    /**
     * Main trigger 0 also owns an ordinary looping animation 80ms [0.90,0.95], priority 10.
     * Stage PLAY trigger 1 mustFinish 100ms [0.50,0.60], priority 1; FINISH trigger 2 50ms [0.70,0.80], priority 2.
     */
    private static byte[] mainOwnFixture() throws IOException {
        var s = new ByteArrayOutputStream();
        gestureMain(s);
        stageTrigger(s, 1, 0, 16);
        stageTrigger(s, 2, 0, 0);
        rotAnimation(s, 0, 10, 80, 0.90, 0.95); // main trigger's own ordinary animation
        rotAnimation(s, 1, 1, 100, 0.50, 0.60);
        rotAnimation(s, 2, 2, 50, 0.70, 0.80);
        endStream(s, 0);
        return model(s.toByteArray());
    }

    @Test void mainTriggerOwnOrdinaryAnimationsRunAlongsideItsStagedGroup() throws Exception {
        withSession(mainOwnFixture(), ss -> {
            check(ss, 0.90, 0, 0.0, "0ms: main own ordinary animation and staged PLAY both start; priority 10 own wins");
            check(ss, 0.90, 0, 0.6, "30ms: own elapsed 30/80 -> first frame, overrides PLAY .50");
            check(ss, 0.95, 0, 0.9, "45ms: own elapsed 45/80 -> second frame, overrides PLAY .50");
            check(ss, 0.95, 1, 0.2, "60ms: own still active (60/80=.75); staged PLAY .60 is applied first and overridden");
            checkOff(ss, 0.60, 1, 0.4, "70ms: main closes -> own ordinary animation leaves; mustFinish staged PLAY still writes .60");
            checkOff(ss, 0.60, 1, 0.8, "90ms: staged PLAY still held");
            checkOff(ss, 0.70, 2, 0.0, "100ms: PLAY completes -> staged FINISH .70, own animation no longer contributes");
            checkOff(ss, 0.70, 2, 0.2, "110ms: FINISH first frame");
            checkOff(ss, 0.80, 2, 0.6, "130ms: FINISH second frame");
            checkOff(ss, 0.0, 3, 0.0, "150ms: FINISH completes -> bind");
            checkOff(ss, 0.0, 3, 0.02, "151ms: removed");
        });
    }

    @Test void sameTickAndPartialReplayReturnsCommittedFrameWithoutAdvancingState() throws Exception {
        withSession(nonLoopFixture(), ss -> {
            float first = ss.at(0, 0.0);
            assertEquals(0.30, first, EPS);
            assertEquals(first, ss.at(0, 0.0), EPS, "same start frame replay does not reset startMillis");
            check(ss, 0.30, 0, 0.6, "30ms");
            check(ss, 0.40, 1, 0.0, "50ms");
            check(ss, 0.40, 1, 0.96, "98ms");
            float boundary = ss.at(2, 0.0); // 100ms: writes phase 0 and marks finished
            assertEquals(0.30, boundary, EPS);
            assertEquals(boundary, ss.at(2, 0.0), EPS, "replay at finished boundary keeps the committed boundary frame");
            float after = ss.at(2, 0.2); // 110ms: finished, bind
            assertEquals(0.0, after, EPS);
            assertEquals(after, ss.at(2, 0.2), EPS, "replay after finished cannot restart or un-finish");
            assertEquals(0.0, ss.at(2, 0.8), EPS, "140ms remains finished");
        });
        withSession(noMustFixture(), ss -> {
            check(ss, 0.50, 0, 0.0, "staged: 0ms");
            float replay = ss.at(0, 0.0);
            assertEquals(0.50, replay, EPS, "replay of first staged frame does not re-prepare/zero offsets differently");
            check(ss, 0.50, 0, 0.6, "30ms");
            check(ss, 0.60, 1, 0.0, "50ms");
            check(ss, 0.60, 1, 0.6, "80ms");
            float finishStart = ss.off(1, 0.8); // 90ms: closes PLAY and enters FINISH
            assertEquals(0.70, finishStart, EPS);
            assertEquals(finishStart, ss.off(1, 0.8), EPS, "replay at PLAY->FINISH transition keeps FINISH offsets");
            checkOff(ss, 0.70, 2, 0.0, "100ms");
            checkOff(ss, 0.80, 2, 0.4, "120ms");
            float finishEnd = ss.off(2, 0.8); // 140ms: lastFrame reaches offset+duration, no write
            assertEquals(0.0, finishEnd, EPS);
            assertEquals(finishEnd, ss.off(2, 0.8), EPS, "replay at FINISH completion returns the same bind frame");
            assertEquals(0.0, ss.off(2, 0.82), EPS, "141ms: group removed, stays bind");
            assertEquals(0.0, ss.off(2, 0.82), EPS, "replay after removal stays bind");
        });
    }
}
