package dev.spm.core.api.action;

/**
 * The layer an action plays on.
 *
 * <p><strong>The declaration order is the layer order</strong>: a channel declared later is
 * composited above every channel declared before it. Never reorder or insert in the middle;
 * new channels may only be appended.
 */
public enum ActionChannel {
    /** Base movement: idle, walk, run, swim, climb, fly. */
    LOCOMOTION,
    /** Full-body states that replace locomotion: death, sleep, riding, being hit. */
    BODY_POSE,
    /** Holding an item. */
    ITEM_HOLD,
    /** Using an item (eating, drawing a bow, blocking, charging a lance). */
    ITEM_USE,
    /** Swinging or attacking with an item or an empty hand. */
    ITEM_SWING,
    /** Emotes triggered on purpose by the player or a script. */
    EMOTE,
    /** Armor-driven additive layers. */
    ARMOR,
    /** Always-on additive layers: blinking, breathing, hair. */
    PARALLEL,
    /** First-person-only arm actions. */
    FIRST_PERSON,
    /** Cross-mod compatibility actions. */
    COMPAT;

    /**
     * Returns the composition layer of this channel; higher layers draw above lower ones.
     *
     * @return the layer index, equal to the declaration position
     */
    public int layer() {
        return ordinal();
    }

    /**
     * Tests whether this channel composites above another.
     *
     * @param other the channel to compare against
     * @return {@code true} if this channel's layer is strictly higher
     */
    public boolean isAbove(ActionChannel other) {
        return layer() > other.layer();
    }
}
