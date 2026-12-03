package dev.spm.core.api.action.runtime;

/**
 * Semantic weapon family of an item held (or used) by the actor.
 *
 * <p>Carried in with the adaptive action state machine: the Host samples the live item stack and
 * reports the family here, so every rule that branches on "is this a lance / spear / trident / mace"
 * lives in the kernel instead of the Host predicate chains. {@link #NONE} means "ordinary item",
 * which routes through the generic {@code item_hold:*} / {@code item_use:*} / {@code item_swing:*}
 * variants.
 */
public enum WeaponKind {
    /** No special weapon semantics; the generic item variants apply. */
    NONE,
    /** Trident: distinct hold/use/swing clips, never reuses the spear conventions. */
    TRIDENT,
    /** Lance: hold/charge/jab/lunge have their own action IDs and render contexts. */
    LANCE,
    /** Spear: YSM legacy authors name spear clips where vanilla uses trident (see {@code ModelBindingCompiler}). */
    SPEAR,
    /** Mace: the only weapon whose legacy YSM clips are prefixed with the {@code $minecraft:mace} infix. */
    MACE
}
