package dev.spm.core.api.action;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Everything the engine knows about an action, independent of any model or format.
 *
 * <p>A descriptor deliberately has no duration and no keyframes: timing always comes from the
 * clip a model resolves to. Format differences appear only in {@link #supports()} and
 * {@link #requiredFor()}; the rest is format-neutral.
 *
 * @param id the stable semantic ID
 * @param ordinal the canonical, append-only ordinal used on the wire
 * @param channel the layer the action plays on
 * @param priority priority within the channel, {@value #MIN_PRIORITY}..{@value #MAX_PRIORITY}
 * @param interrupt how the action may be replaced while playing
 * @param blendInTicks fixed-step ticks to blend in, 0..{@value #MAX_BLEND_TICKS}
 * @param blendOutTicks fixed-step ticks to blend out, 0..{@value #MAX_BLEND_TICKS}
 * @param playMode how the resolved clip is played
 * @param firstPersonOnly whether the action exists only in first-person view
 * @param additive whether the action is added on top of lower layers rather than replacing them
 * @param bones the semantic bones driven
 * @param fallbackGroup the catalog fallback group name, or {@code null} for none
 * @param supports the formats on which the action can be resolved at all
 * @param requiredFor the formats on which the action must resolve; a subset of {@code supports}
 */
public record ActionDescriptor(
        ActionId id,
        int ordinal,
        ActionChannel channel,
        int priority,
        InterruptPolicy interrupt,
        int blendInTicks,
        int blendOutTicks,
        PlayMode playMode,
        boolean firstPersonOnly,
        boolean additive,
        BoneTargets bones,
        String fallbackGroup,
        Set<ActionFormatKind> supports,
        Set<ActionFormatKind> requiredFor) {
    /** Lowest priority. */
    public static final int MIN_PRIORITY = 0;
    /** Highest priority. */
    public static final int MAX_PRIORITY = 4;
    /** Longest accepted blend, in fixed-step ticks. */
    public static final int MAX_BLEND_TICKS = 100;
    /** Largest ordinal representable by the action-state wire. */
    public static final int MAX_ORDINAL = Short.MAX_VALUE;

    private static final Pattern GROUP_NAME = Pattern.compile("[a-z0-9_]+(?:\\.[a-z0-9_]+)*");

    /**
     * Validates every field and freezes the capability sets.
     *
     * @param id the stable semantic ID
     * @param ordinal the canonical ordinal
     * @param channel the channel
     * @param priority the priority
     * @param interrupt the interrupt policy
     * @param blendInTicks blend-in ticks
     * @param blendOutTicks blend-out ticks
     * @param playMode the play mode
     * @param firstPersonOnly first-person only flag
     * @param additive additive flag
     * @param bones driven bones
     * @param fallbackGroup fallback group or {@code null}
     * @param supports supported formats
     * @param requiredFor required formats
     */
    public ActionDescriptor {
        require(id != null, "id is null");
        require(ordinal >= 0 && ordinal <= MAX_ORDINAL, id + ": ordinal " + ordinal + " out of range");
        require(channel != null, id + ": channel is null");
        require(priority >= MIN_PRIORITY && priority <= MAX_PRIORITY, id + ": priority " + priority + " out of range");
        require(interrupt != null, id + ": interrupt is null");
        require(blendInTicks >= 0 && blendInTicks <= MAX_BLEND_TICKS, id + ": blendInTicks out of range");
        require(blendOutTicks >= 0 && blendOutTicks <= MAX_BLEND_TICKS, id + ": blendOutTicks out of range");
        require(playMode != null, id + ": playMode is null");
        require(bones != null, id + ": bones is null");
        require(fallbackGroup == null || GROUP_NAME.matcher(fallbackGroup).matches(),
                id + ": invalid fallback group name '" + fallbackGroup + "'");
        require(supports != null && !supports.isEmpty(), id + ": supports must name at least one format");
        require(requiredFor != null, id + ": requiredFor is null");
        supports = freeze(supports);
        requiredFor = freeze(requiredFor);
        require(supports.containsAll(requiredFor), id + ": requiredFor " + requiredFor + " is not a subset of supports " + supports);
    }

    private static Set<ActionFormatKind> freeze(Set<ActionFormatKind> formats) {
        EnumSet<ActionFormatKind> copy = EnumSet.noneOf(ActionFormatKind.class);
        for (ActionFormatKind format : formats) {
            require(format != null, "format set contains null");
            copy.add(format);
        }
        return Collections.unmodifiableSet(copy);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    /**
     * Returns the fallback group name.
     *
     * @return the group, or empty when the action has none
     */
    public Optional<String> fallbackGroupName() {
        return Optional.ofNullable(fallbackGroup);
    }

    /**
     * Tests whether the action can be resolved on a format at all.
     *
     * @param format the format family
     * @return {@code true} if declared in {@code supports}
     */
    public boolean supports(ActionFormatKind format) {
        return supports.contains(format);
    }

    /**
     * Tests whether the action must resolve on a format.
     *
     * @param format the format family
     * @return {@code true} if declared in {@code requiredFor}
     */
    public boolean requiredFor(ActionFormatKind format) {
        return requiredFor.contains(format);
    }
}
