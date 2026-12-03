package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionCatalog;
import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionDescriptor;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionResolutionSource;
import dev.spm.core.api.action.InterruptPolicy;
import dev.spm.core.api.action.PlayMode;
import dev.spm.core.api.action.ResolvedClipName;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Construction, clamping and perspective accessors of {@link ActionSelection}. */
class ActionSelectionTest {

    private static final ResolvedClipName IDLE_CLIP =
            new ResolvedClipName("idle", ActionResolutionSource.MODEL, List.of("model:action.idle"));

    private static ActionSelection selection(PlayMode playMode, float weight) {
        return new ActionSelection(
                ActionId.of("action.idle"),
                ActionChannel.LOCOMOTION,
                100,
                InterruptPolicy.CHANNEL_PRIORITY,
                playMode,
                3,
                4,
                false,
                weight,
                false,
                IDLE_CLIP,
                null);
    }

    @Test
    void fromDescriptorCopiesEveryDescriptorField() {
        ActionDescriptor descriptor = ActionCatalog.defaultCatalog().require(ActionId.of("action.idle"));

        ActionSelection selection = ActionSelection.fromDescriptor(
                descriptor, IDLE_CLIP, 0.5f, descriptor.interrupt() == InterruptPolicy.NEVER, ActionContext.Hand.MAIN);

        assertEquals(descriptor.id(), selection.actionId());
        assertEquals(descriptor.channel(), selection.channel());
        assertEquals(descriptor.priority(), selection.priority());
        assertEquals(descriptor.interrupt(), selection.interruptPolicy());
        assertEquals(descriptor.playMode(), selection.playMode());
        assertEquals(descriptor.blendInTicks(), selection.blendInTicks());
        assertEquals(descriptor.blendOutTicks(), selection.blendOutTicks());
        assertEquals(descriptor.additive(), selection.additive());
        assertEquals(0.5f, selection.weight());
        assertEquals(descriptor.interrupt() == InterruptPolicy.NEVER, selection.lockedUntilFinished());
        assertEquals(IDLE_CLIP, selection.resolvedClip());
        assertEquals(ActionContext.Hand.MAIN, selection.hand());
    }

    @Test
    void weightIsClampedToUnitRangeAndNonFiniteFallsBackToOne() {
        assertEquals(0.0f, selection(PlayMode.LOOP, -3.0f).weight());
        assertEquals(1.0f, selection(PlayMode.LOOP, 7.5f).weight());
        assertEquals(1.0f, selection(PlayMode.LOOP, Float.NaN).weight());
        assertEquals(1.0f, selection(PlayMode.LOOP, Float.POSITIVE_INFINITY).weight());
        assertEquals(0.25f, selection(PlayMode.LOOP, 0.25f).weight());
    }

    @Test
    void requiredReferencesAreValidated() {
        ResolvedClipName clip = IDLE_CLIP;
        assertThrows(NullPointerException.class, () -> new ActionSelection(
                null, ActionChannel.LOCOMOTION, 0, InterruptPolicy.CHANNEL_PRIORITY,
                PlayMode.LOOP, 0, 0, false, 1.0f, false, clip, null));
        assertThrows(NullPointerException.class, () -> new ActionSelection(
                ActionId.of("action.idle"), null, 0, InterruptPolicy.CHANNEL_PRIORITY,
                PlayMode.LOOP, 0, 0, false, 1.0f, false, clip, null));
        assertThrows(NullPointerException.class, () -> ActionSelection.fromDescriptor(null, clip, 1.0f, false, null));
    }

    @Test
    void clipAccessorsDelegateToTheResolvedClip() {
        ActionSelection model = selection(PlayMode.LOOP, 1.0f);
        assertEquals("idle", model.clipName());
        assertEquals(ActionResolutionSource.MODEL, model.source());
        assertTrue(model.hasClip());
        assertTrue(model.isAvailable());

        ActionSelection unavailable = new ActionSelection(
                ActionId.of("action.wave"), ActionChannel.EMOTE, 10, InterruptPolicy.ONLY_IF_IDLE,
                PlayMode.ONCE, 0, 0, false, 1.0f, false,
                new ResolvedClipName(null, ActionResolutionSource.UNAVAILABLE, List.of()), null);
        assertNull(unavailable.clipName());
        assertFalse(unavailable.hasClip());
        assertFalse(unavailable.isAvailable());

        ActionSelection vanilla = new ActionSelection(
                ActionId.of("action.walk"), ActionChannel.LOCOMOTION, 10, InterruptPolicy.CHANNEL_PRIORITY,
                PlayMode.LOOP, 0, 0, false, 1.0f, false,
                new ResolvedClipName(null, ActionResolutionSource.VANILLA_HUMANOID, List.of()), null);
        assertFalse(vanilla.hasClip());
        assertTrue(vanilla.isAvailable());
    }

    @Test
    void loopModeNamesMatchTheSceneCodedLoopModeConstants() {
        assertEquals("PLAY_ONCE", selection(PlayMode.ONCE, 1.0f).codedLoopModeName());
        assertEquals("LOOP", selection(PlayMode.LOOP, 1.0f).codedLoopModeName());
        assertEquals("HOLD_ON_LAST_FRAME", selection(PlayMode.HOLD_LAST, 1.0f).codedLoopModeName());
        assertEquals("CLIP_DEFAULT", selection(PlayMode.CLIP_DEFAULT, 1.0f).codedLoopModeName());
    }

    @Test
    void recordsCompareByValue() {
        assertEquals(selection(PlayMode.LOOP, 1.0f), selection(PlayMode.LOOP, 1.0f));
        assertEquals(selection(PlayMode.LOOP, 1.0f).hashCode(), selection(PlayMode.LOOP, 1.0f).hashCode());
        assertNotEquals(selection(PlayMode.LOOP, 1.0f), selection(PlayMode.ONCE, 1.0f));
    }
}
