package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionPerspective;
import dev.spm.core.api.action.ActionResolutionSource;
import dev.spm.core.api.action.InterruptPolicy;
import dev.spm.core.api.action.PlayMode;
import dev.spm.core.api.action.ResolvedClipName;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Channel ordering and per-perspective accessors of {@link ActionFrame}. */
class ActionFrameTest {

    private static ActionSelection selection(String id, ActionChannel channel, int priority, String clipName) {
        ResolvedClipName clip = clipName == null
                ? new ResolvedClipName(null, ActionResolutionSource.VANILLA_HUMANOID, List.of())
                : new ResolvedClipName(clipName, ActionResolutionSource.MODEL, List.of("model:" + clipName));
        return new ActionSelection(ActionId.of(id), channel, priority, InterruptPolicy.CHANNEL_PRIORITY,
                PlayMode.LOOP, 0, 0, false, 1.0f, false, clip, null);
    }

    @Test
    void selectionsAreSortedByChannelThenPriority() {
        ActionSelection emote = selection("action.wave", ActionChannel.EMOTE, 10, "wave");
        ActionSelection locomotionHigh = selection("action.run", ActionChannel.LOCOMOTION, 200, "run");
        ActionSelection locomotionLow = selection("action.idle", ActionChannel.LOCOMOTION, 100, "idle");

        ActionFrame frame = new ActionFrame(List.of(emote, locomotionHigh, locomotionLow), List.of());

        assertEquals(List.of(locomotionLow, locomotionHigh, emote), frame.thirdPerson());
    }

    @Test
    void nullAndEmptyListsNormalizeToAnEmptyImmutableFrame() {
        ActionFrame frame = new ActionFrame(null, null);
        assertTrue(frame.thirdPerson().isEmpty());
        assertTrue(frame.firstPerson().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> frame.thirdPerson().add(selection("action.wave", ActionChannel.EMOTE, 0, "wave")));
        assertSame(ActionFrame.empty(), ActionFrame.empty());
        assertEquals(ActionFrame.empty(), frame);
        assertThrows(NullPointerException.class,
                () -> new ActionFrame(Arrays.asList((ActionSelection) null), List.of()));
    }

    @Test
    void perspectiveAccessorsNeverMixTheTwoLayers() {
        ActionSelection third = selection("action.idle", ActionChannel.LOCOMOTION, 100, "idle");
        ActionSelection first = selection("action.item_hold:sword", ActionChannel.FIRST_PERSON, 100, "fp_hold_sword");
        ActionFrame frame = new ActionFrame(List.of(third), List.of(first));

        assertEquals(List.of(third), frame.forPerspective(ActionPerspective.THIRD_PERSON));
        assertEquals(List.of(first), frame.forPerspective(ActionPerspective.FIRST_PERSON));
        assertEquals(List.of(third), frame.byChannel(ActionPerspective.THIRD_PERSON, ActionChannel.LOCOMOTION));
        assertTrue(frame.byChannel(ActionPerspective.FIRST_PERSON, ActionChannel.LOCOMOTION).isEmpty());
        assertEquals(third, frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.LOCOMOTION).orElseThrow());
        assertTrue(frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.EMOTE).isEmpty());
        assertThrows(NullPointerException.class, () -> frame.forPerspective(null));
        assertThrows(NullPointerException.class, () -> frame.byChannel(ActionPerspective.THIRD_PERSON, null));
    }

    @Test
    void actionIdsAndClipNamesSkipUnresolvedSelections() {
        ActionSelection resolved = selection("action.wave", ActionChannel.EMOTE, 10, "wave");
        ActionSelection unresolved = selection("action.compat.parcool", ActionChannel.COMPAT, 0, null);
        ActionFrame frame = new ActionFrame(List.of(unresolved, resolved), List.of());

        // Channel order decides: EMOTE (5) sorts before COMPAT (9).
        assertEquals(List.of(ActionId.of("action.wave"), ActionId.of("action.compat.parcool")),
                frame.actionIds(ActionPerspective.THIRD_PERSON));
        assertEquals(List.of("wave"), frame.clipNames(ActionPerspective.THIRD_PERSON));
        assertTrue(frame.firstPerson().isEmpty());
    }
}
