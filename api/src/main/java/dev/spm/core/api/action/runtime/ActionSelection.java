package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionDescriptor;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionResolutionSource;
import dev.spm.core.api.action.InterruptPolicy;
import dev.spm.core.api.action.PlayMode;
import dev.spm.core.api.action.ResolvedClipName;

import java.util.Objects;

/**
 * Single semantic action selected on a specific {@link ActionChannel} for one frame.
 *
 * <p>The loop-mode bridge returns the {@code scene} module's {@code CodedLoopMode} constant
 * <em>name</em> instead of the enum value: this module is the dependency-free API layer the
 * {@code scene} module builds on, so it cannot reference that type. {@link #codedLoopModeName()}
 * yields exactly {@code "PLAY_ONCE"}, {@code "LOOP"}, {@code "HOLD_ON_LAST_FRAME"} or
 * {@code "CLIP_DEFAULT"}, which the Host converts with {@code CodedLoopMode.valueOf(...)}.
 *
 * @param actionId the semantic action
 * @param channel the layer the action plays on
 * @param priority the resolved priority inside the channel
 * @param interruptPolicy how the action yields to later actions
 * @param playMode the authored playback mode
 * @param blendInTicks blend-in duration
 * @param blendOutTicks blend-out duration
 * @param additive whether the action composites additively
 * @param weight the blend weight, clamped to {@code [0, 1]}
 * @param lockedUntilFinished whether the action holds the channel until it is marked finished
 * @param resolvedClip the resolved clip (may be an unavailable / vanilla-humanoid placeholder)
 * @param hand the hand the action was selected for, or {@code null} for full-body actions
 */
public record ActionSelection(
        ActionId actionId,
        ActionChannel channel,
        int priority,
        InterruptPolicy interruptPolicy,
        PlayMode playMode,
        int blendInTicks,
        int blendOutTicks,
        boolean additive,
        float weight,
        boolean lockedUntilFinished,
        ResolvedClipName resolvedClip,
        ActionContext.Hand hand) {

    public ActionSelection {
        Objects.requireNonNull(actionId, "actionId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(interruptPolicy, "interruptPolicy");
        Objects.requireNonNull(playMode, "playMode");
        Objects.requireNonNull(resolvedClip, "resolvedClip");
        if (!Float.isFinite(weight)) {
            weight = 1.0f;
        }
        weight = Math.max(0.0f, Math.min(1.0f, weight));
    }

    /**
     * Builds a selection from a catalog descriptor.
     *
     * @param descriptor the catalog descriptor
     * @param resolvedClip the resolved clip
     * @param weight the blend weight
     * @param lockedUntilFinished whether the action holds the channel until finished
     * @param hand the hand, may be {@code null}
     * @return the selection
     */
    public static ActionSelection fromDescriptor(
            ActionDescriptor descriptor,
            ResolvedClipName resolvedClip,
            float weight,
            boolean lockedUntilFinished,
            ActionContext.Hand hand) {
        Objects.requireNonNull(descriptor, "descriptor");
        return new ActionSelection(
                descriptor.id(),
                descriptor.channel(),
                descriptor.priority(),
                descriptor.interrupt(),
                descriptor.playMode(),
                descriptor.blendInTicks(),
                descriptor.blendOutTicks(),
                descriptor.additive(),
                weight,
                lockedUntilFinished,
                resolvedClip,
                hand);
    }

    /**
     * Returns the resolved clip name.
     *
     * @return the clip name, or {@code null} when no model / library clip matched
     */
    public String clipName() {
        return this.resolvedClip.clipName();
    }

    /**
     * Returns which resolver tier produced the clip.
     *
     * @return the resolution source
     */
    public ActionResolutionSource source() {
        return this.resolvedClip.source();
    }

    /**
     * Tests whether a concrete clip name was resolved.
     *
     * @return {@code true} when {@link #clipName()} is present
     */
    public boolean hasClip() {
        return this.resolvedClip.hasClip();
    }

    /**
     * Tests whether the action can actually play (model clip, engine library clip or vanilla
     * fallback).
     *
     * @return {@code true} when the action is available
     */
    public boolean isAvailable() {
        return this.resolvedClip.isAvailable();
    }

    /**
     * Returns the name of the {@code dev.spm.core.scene.CodedLoopMode} constant this selection maps
     * onto, so the Host can convert it without this module depending on {@code scene}.
     *
     * @return the loop-mode constant name
     */
    public String codedLoopModeName() {
        return switch (this.playMode) {
            case ONCE -> "PLAY_ONCE";
            case LOOP -> "LOOP";
            case HOLD_LAST -> "HOLD_ON_LAST_FRAME";
            case CLIP_DEFAULT -> "CLIP_DEFAULT";
        };
    }
}
