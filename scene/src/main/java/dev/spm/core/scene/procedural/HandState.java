package dev.spm.core.scene.procedural;

import java.util.Objects;

/**
 * Immutable inventory-side state of one hand: which item category it holds and whether a
 * crossbow in that hand is charged.
 *
 * <p>Corresponds to the host {@code Player.getItemInHand(hand)} plus
 * {@code CrossbowItem.isCharged(stack)} checks in {@code applyPassiveHoldPose} /
 * {@code applyUsePose} (host lines 362-388 / 401-451). Both checks need an {@code ItemStack};
 * the adapter performs them and hands over the resulting value.</p>
 *
 * @param item    held item category, never {@code null}
 * @param charged whether a crossbow in this hand is charged (ignored for other kinds)
 */
public record HandState(HeldItemKind item, boolean charged) {
    public HandState {
        Objects.requireNonNull(item, "item");
    }

    /** Empty hand. */
    public static final HandState EMPTY = new HandState(HeldItemKind.NONE, false);

    /** Uncharged hand holding {@code item}. */
    public static HandState holding(HeldItemKind item) {
        return new HandState(item, false);
    }

    /** Hand holding {@code item} with an explicit charged flag. */
    public static HandState of(HeldItemKind item, boolean charged) {
        return new HandState(item, charged);
    }

    public boolean isEmpty() {
        return item.isEmpty();
    }
}
