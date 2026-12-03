package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionId;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bounded, deduplicated SHADOW diff recording of {@link ActionShadowRecorder}. */
class ActionShadowRecorderTest {

    @Test
    void identicalSelectionsRecordNothing() {
        ActionShadowRecorder recorder = new ActionShadowRecorder();

        assertFalse(recorder.recordIfDifferent("m", ActionChannel.LOCOMOTION, null, "idle", "idle"));
        assertFalse(recorder.recordIfDifferent("m", ActionChannel.LOCOMOTION, null, null, ""));
        assertEquals(0, recorder.count());
    }

    @Test
    void differentSelectionsAreDeduplicatedAndCounted() {
        ActionShadowRecorder recorder = new ActionShadowRecorder();
        ActionId id = ActionId.of("action.item_hold:sword");

        assertTrue(recorder.recordIfDifferent("m", ActionChannel.ITEM_HOLD, id, "hold_mainhand:sword", "sword_idle"));
        assertTrue(recorder.recordIfDifferent("m", ActionChannel.ITEM_HOLD, id, "hold_mainhand:sword", "sword_idle"));
        assertEquals(1, recorder.count());

        ActionShadowRecorder.DiffEntry entry = recorder.entries().get(0);
        assertEquals("m", entry.modelId());
        assertEquals(ActionChannel.ITEM_HOLD, entry.channel());
        assertEquals(id, entry.actionId());
        assertEquals("hold_mainhand:sword", entry.legacyClip());
        assertEquals("sword_idle", entry.newClip());
        assertEquals(2, entry.occurrences());
    }

    @Test
    void nullModelAndClipNamesAreNormalized() {
        ActionShadowRecorder recorder = new ActionShadowRecorder();

        assertTrue(recorder.recordIfDifferent(null, ActionChannel.EMOTE, null, null, "wave"));
        ActionShadowRecorder.DiffEntry entry = recorder.entries().get(0);
        assertEquals("unknown", entry.modelId());
        assertEquals("<none>", entry.legacyClip());
        assertEquals("wave", entry.newClip());
    }

    @Test
    void recordingIsBoundedAndEvictsTheOldestRow() {
        ActionShadowRecorder recorder = new ActionShadowRecorder();
        for (int i = 0; i < 600; i++) {
            recorder.recordIfDifferent("m" + i, ActionChannel.LOCOMOTION, null, "<none>", "clip" + i);
        }

        assertEquals(512, recorder.count());
        assertEquals("m88", recorder.entries().get(0).modelId());
        assertEquals("m599", recorder.entries().get(recorder.count() - 1).modelId());
    }

    @Test
    void markdownTableUsesTheShadowLedgerSchema() {
        ActionShadowRecorder recorder = new ActionShadowRecorder();
        recorder.recordIfDifferent("model_a", ActionChannel.EMOTE, ActionId.of("action.wave"), "wave", "<none>");

        String table = recorder.formatMarkdownTable();

        assertTrue(table.startsWith("| 模型 | 动作 ID | LEGACY 选中 | NEW 选中 | 判定 | 理由 |\n|---|---|---|---|---|---|\n"));
        assertTrue(table.contains("| model_a | action.wave | wave | <none> | pending | occurrences=1 |"));
        assertEquals(3, table.lines().count());
    }

    @Test
    void clearDropsEveryRowAndGlobalIsShared() {
        ActionShadowRecorder recorder = new ActionShadowRecorder();
        recorder.recordIfDifferent("m", ActionChannel.EMOTE, null, "a", "b");
        recorder.clear();

        assertEquals(0, recorder.count());
        assertTrue(recorder.entries().isEmpty());
        assertEquals(List.of(), recorder.entries());

        assertSame(ActionShadowRecorder.global(), ActionShadowRecorder.global());
    }

    @Test
    void verbosityProbeIsInjectableAndResetsToSilent() {
        ActionShadowRecorder.setDebugEnabled(() -> true);
        assertTrue(ActionShadowRecorder.isDebugEnabled());

        ActionShadowRecorder.setDebugEnabled(null);
        assertFalse(ActionShadowRecorder.isDebugEnabled());
    }
}
