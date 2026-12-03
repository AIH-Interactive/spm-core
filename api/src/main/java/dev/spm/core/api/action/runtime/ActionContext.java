package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionFormatKind;
import dev.spm.core.api.action.ActionId;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Pure, immutable per-frame evaluation context for {@link ActionStateMachine}.
 *
 * <p>Decoupled from live entities so matrix / parity tests can evaluate the exact same
 * state-machine rules headlessly while runtime callers build an instance from the Host's per-frame
 * action event. Nullable fields are documented here rather than annotated: {@code ridingKind},
 * {@code requestedEmote}, {@code rawCustomAnimation}, {@code molangEvaluator} and
 * {@code scriptEvaluator} may all be {@code null} and every accessor returns exactly what was
 * supplied.
 */
public final class ActionContext {

    /** Which hand an item action applies to. */
    public enum Hand {
        MAIN,
        OFF
    }

    /** Armor slots that can add an armor-driven layer in YSM models. */
    public enum ArmorSlot {
        HEAD,
        CHEST,
        LEGS,
        FEET
    }

    /**
     * Semantic description of one hand's item.
     *
     * @param empty whether the hand holds nothing
     * @param itemType the concrete item type id reported by the Host
     * @param importedItemType the model-imported item type override, empty when unused
     * @param weaponKind the semantic weapon family
     * @param useAnimationName the vanilla use-animation name ({@code "none"} when unused)
     * @param chargedCrossbow whether the hand holds a charged crossbow
     * @param fishing whether the hand holds a fishing rod
     */
    public record ItemState(
            boolean empty,
            String itemType,
            String importedItemType,
            WeaponKind weaponKind,
            String useAnimationName,
            boolean chargedCrossbow,
            boolean fishing) {

        /** Canonical empty-hand state. */
        public static final ItemState EMPTY = new ItemState(
                true, "", "", WeaponKind.NONE, "none", false, false);

        public ItemState {
            itemType = itemType == null ? "" : itemType;
            importedItemType = importedItemType == null ? "" : importedItemType;
            weaponKind = weaponKind == null ? WeaponKind.NONE : weaponKind;
            useAnimationName = useAnimationName == null ? "none" : useAnimationName;
        }

        /**
         * Creates a held-weapon state.
         *
         * @param kind the weapon family
         * @param itemType the concrete item type id
         * @param importedItemType the model-imported item type override
         * @param useAnimationName the vanilla use-animation name
         * @return the item state
         */
        public static ItemState ofWeapon(WeaponKind kind, String itemType, String importedItemType, String useAnimationName) {
            return new ItemState(false, itemType, importedItemType, kind, useAnimationName, false, false);
        }

        /**
         * Creates a held ordinary-item state; a {@code null} or empty type yields
         * {@link #EMPTY}.
         *
         * @param itemType the concrete item type id
         * @return the item state
         */
        public static ItemState ofType(String itemType) {
            if (itemType == null || itemType.isEmpty()) {
                return EMPTY;
            }
            return new ItemState(false, itemType, itemType, WeaponKind.NONE, "none", false, false);
        }

        /**
         * Creates the charged-crossbow state, which always wins over the plain {@code crossbow}
         * variant.
         *
         * @return the item state
         */
        public static ItemState ofChargedCrossbow() {
            return new ItemState(false, "crossbow", "crossbow", WeaponKind.NONE, "crossbow", true, false);
        }

        /**
         * Creates the fishing-rod state.
         *
         * @param cast whether the rod is cast
         * @return the item state
         */
        public static ItemState fishingRod(boolean cast) {
            return new ItemState(false, "fishing_rod", "fishing_rod", WeaponKind.NONE, "none", false, cast);
        }
    }

    private final LocomotionSnapshot locomotionSnapshot;
    private final LocomotionState locomotionState;
    private final boolean preview;
    private final boolean parcooling;
    private final boolean onCreateContraption;
    private final VehicleKind ridingKind;
    private final boolean carryingEntity;
    private final boolean sleeping;
    private final ItemState mainHand;
    private final ItemState offHand;
    private final boolean usingItem;
    private final Hand usedHand;
    private final int ticksUsingItem;
    private final boolean swinging;
    private final Hand swingingHand;
    private final boolean swingStarted;
    private final boolean lanceHolding;
    private final boolean lanceUsing;
    private final boolean lanceCharging;
    private final boolean lanceJabbing;
    private final boolean lanceLunging;
    private final boolean lanceRiding;
    private final boolean lanceRidingCharge;
    private final boolean lanceFallFlyingCharge;
    private final ActionId requestedEmote;
    private final String rawCustomAnimation;
    private final Set<ArmorSlot> equippedArmor;
    private final Set<ActionId> activeCompatActions;
    private final boolean taczOwnsFirstPerson;
    private final ActionFormatKind formatKind;
    private final Predicate<String> molangEvaluator;
    private final Predicate<String> scriptEvaluator;

    private ActionContext(Builder b) {
        this.locomotionSnapshot = b.locomotionSnapshot;
        this.preview = b.preview;
        this.parcooling = b.parcooling;
        this.onCreateContraption = b.onCreateContraption;
        this.ridingKind = b.ridingKind;
        this.carryingEntity = b.carryingEntity;
        this.sleeping = b.sleeping || b.locomotionSnapshot.sleeping();
        this.locomotionState = (this.preview || this.parcooling)
                ? LocomotionState.NONE
                : LocomotionStateResolver.resolveState(this.locomotionSnapshot);
        this.mainHand = b.mainHand == null ? ItemState.EMPTY : b.mainHand;
        this.offHand = b.offHand == null ? ItemState.EMPTY : b.offHand;
        this.usingItem = b.usingItem;
        this.usedHand = b.usedHand == null ? Hand.MAIN : b.usedHand;
        this.ticksUsingItem = Math.max(0, b.ticksUsingItem);
        this.swinging = b.swinging;
        this.swingingHand = b.swingingHand == null ? Hand.MAIN : b.swingingHand;
        this.swingStarted = b.swingStarted;
        this.lanceHolding = b.lanceHolding;
        this.lanceUsing = b.lanceUsing;
        this.lanceCharging = b.lanceCharging;
        this.lanceJabbing = b.lanceJabbing;
        this.lanceLunging = b.lanceLunging;
        this.lanceRiding = b.lanceRiding;
        this.lanceRidingCharge = b.lanceRidingCharge;
        this.lanceFallFlyingCharge = b.lanceFallFlyingCharge;
        this.requestedEmote = b.requestedEmote;
        this.rawCustomAnimation = b.rawCustomAnimation;
        this.equippedArmor = b.equippedArmor.isEmpty()
                ? Set.of()
                : Collections.unmodifiableSet(EnumSet.copyOf(b.equippedArmor));
        this.activeCompatActions = b.activeCompatActions.isEmpty()
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(b.activeCompatActions));
        this.taczOwnsFirstPerson = b.taczOwnsFirstPerson;
        this.formatKind = b.formatKind == null ? ActionFormatKind.YSM : b.formatKind;
        this.molangEvaluator = b.molangEvaluator;
        this.scriptEvaluator = b.scriptEvaluator;
    }

    /**
     * Starts building a context; the defaults describe a grounded, idle, empty-handed actor in a YSM
     * model.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Returns the frame's locomotion snapshot.
     *
     * @return the snapshot
     */
    public LocomotionSnapshot locomotionSnapshot() {
        return this.locomotionSnapshot;
    }

    /**
     * Returns the resolved base state; {@link LocomotionState#NONE} for preview and parcool frames.
     *
     * @return the base state
     */
    public LocomotionState locomotionState() {
        return this.locomotionState;
    }

    /**
     * Tests whether this is a headless preview frame (the state machine selects nothing).
     *
     * @return the preview flag
     */
    public boolean preview() {
        return this.preview;
    }

    /**
     * Tests whether a parcool move owns the body this frame.
     *
     * @return the parcool flag
     */
    public boolean parcooling() {
        return this.parcooling;
    }

    /**
     * Tests whether the actor stands on a contraption (compat parcool layer).
     *
     * @return the contraption flag
     */
    public boolean onCreateContraption() {
        return this.onCreateContraption;
    }

    /**
     * Returns the vehicle kind used to pick the riding action, or {@code null} when unknown.
     *
     * @return the vehicle kind, possibly {@code null}
     */
    public VehicleKind ridingKind() {
        return this.ridingKind;
    }

    /**
     * Tests whether the actor carries another entity (compat carry-on layer).
     *
     * @return the carrying flag
     */
    public boolean carryingEntity() {
        return this.carryingEntity;
    }

    /**
     * Tests whether the actor sleeps; the snapshot's own sleeping flag also latches this.
     *
     * @return the sleeping flag
     */
    public boolean sleeping() {
        return this.sleeping;
    }

    /**
     * Returns the main-hand item state.
     *
     * @return the main-hand state
     */
    public ItemState mainHand() {
        return this.mainHand;
    }

    /**
     * Returns the off-hand item state.
     *
     * @return the off-hand state
     */
    public ItemState offHand() {
        return this.offHand;
    }

    /**
     * Returns the item state of one hand.
     *
     * @param hand the hand
     * @return the item state, {@link ItemState#EMPTY} for a {@code null} hand
     */
    public ItemState itemInHand(Hand hand) {
        return hand == Hand.OFF ? this.offHand : this.mainHand;
    }

    /**
     * Tests whether the actor uses an item this frame.
     *
     * @return the using flag
     */
    public boolean usingItem() {
        return this.usingItem;
    }

    /**
     * Returns the hand that is using an item.
     *
     * @return the used hand
     */
    public Hand usedHand() {
        return this.usedHand;
    }

    /**
     * Returns how many ticks the item has been in use.
     *
     * @return the clamped, non-negative tick count
     */
    public int ticksUsingItem() {
        return this.ticksUsingItem;
    }

    /**
     * Tests whether the actor swings this frame.
     *
     * @return the swinging flag
     */
    public boolean swinging() {
        return this.swinging;
    }

    /**
     * Returns the hand that is swinging.
     *
     * @return the swinging hand
     */
    public Hand swingingHand() {
        return this.swingingHand;
    }

    /**
     * Tests whether the current swing started this frame.
     *
     * @return the swing-start flag
     */
    public boolean swingStarted() {
        return this.swingStarted;
    }

    /**
     * Tests whether a lance is merely held (no charge, jab or lunge).
     *
     * @return the lance-hold flag
     */
    public boolean lanceHolding() {
        return this.lanceHolding;
    }

    /**
     * Tests whether a lance is in use.
     *
     * @return the lance-use flag
     */
    public boolean lanceUsing() {
        return this.lanceUsing;
    }

    /**
     * Tests whether a lance is charging.
     *
     * @return the lance-charge flag
     */
    public boolean lanceCharging() {
        return this.lanceCharging;
    }

    /**
     * Tests whether a lance is jabbing.
     *
     * @return the lance-jab flag
     */
    public boolean lanceJabbing() {
        return this.lanceJabbing;
    }

    /**
     * Tests whether a lance is lunging.
     *
     * @return the lance-lunge flag
     */
    public boolean lanceLunging() {
        return this.lanceLunging;
    }

    /**
     * Tests whether a lance is held while riding.
     *
     * @return the lance-riding flag
     */
    public boolean lanceRiding() {
        return this.lanceRiding;
    }

    /**
     * Tests whether a lance charges while riding.
     *
     * @return the lance-riding-charge flag
     */
    public boolean lanceRidingCharge() {
        return this.lanceRidingCharge;
    }

    /**
     * Tests whether a lance charges while gliding.
     *
     * @return the lance-fall-flying-charge flag
     */
    public boolean lanceFallFlyingCharge() {
        return this.lanceFallFlyingCharge;
    }

    /**
     * Returns the emote the player or a script requested this frame, or {@code null} for none.
     *
     * @return the requested emote, possibly {@code null}
     */
    public ActionId requestedEmote() {
        return this.requestedEmote;
    }

    /**
     * Returns the raw custom-animation request of this frame, or {@code null} for none.
     *
     * @return the raw request, possibly {@code null}
     */
    public String rawCustomAnimation() {
        return this.rawCustomAnimation;
    }

    /**
     * Returns the equipped armor slots (immutable).
     *
     * @return the armor slots
     */
    public Set<ArmorSlot> equippedArmor() {
        return this.equippedArmor;
    }

    /**
     * Returns the compat actions active this frame (immutable, insertion-ordered).
     *
     * @return the active compat action ids
     */
    public Set<ActionId> activeCompatActions() {
        return this.activeCompatActions;
    }

    /**
     * Tests whether the TACZ compat mod owns the first-person view this frame.
     *
     * @return the TACZ ownership flag
     */
    public boolean taczOwnsFirstPerson() {
        return this.taczOwnsFirstPerson;
    }

    /**
     * Returns the binder family of the model being evaluated.
     *
     * @return the format kind
     */
    public ActionFormatKind formatKind() {
        return this.formatKind;
    }

    /**
     * Evaluates a Molang expression through the Host-supplied evaluator. Any missing evaluator,
     * {@code null} or empty expression yields {@code false}, so a headless context never triggers a
     * Molang action.
     *
     * @param expression the Molang expression
     * @return the Host evaluator's verdict
     */
    public boolean evaluateMolang(String expression) {
        if (expression == null || expression.isEmpty() || this.molangEvaluator == null) {
            return false;
        }
        return this.molangEvaluator.test(expression);
    }

    /**
     * Evaluates a script / Lua signal name through the Host-supplied evaluator. Any missing
     * evaluator, {@code null} or empty signal yields {@code false}.
     *
     * @param signalName the script signal name
     * @return the Host evaluator's verdict
     */
    public boolean evaluateScriptSignal(String signalName) {
        if (signalName == null || signalName.isEmpty() || this.scriptEvaluator == null) {
            return false;
        }
        return this.scriptEvaluator.test(signalName);
    }

    /** Builder for {@link ActionContext}; every {@code null} argument is normalized, never rejected. */
    public static final class Builder {
        private LocomotionSnapshot locomotionSnapshot = LocomotionSnapshot.builder().onGround(true).build();
        private boolean preview;
        private boolean parcooling;
        private boolean onCreateContraption;
        private VehicleKind ridingKind;
        private boolean carryingEntity;
        private boolean sleeping;
        private ItemState mainHand = ItemState.EMPTY;
        private ItemState offHand = ItemState.EMPTY;
        private boolean usingItem;
        private Hand usedHand = Hand.MAIN;
        private int ticksUsingItem;
        private boolean swinging;
        private Hand swingingHand = Hand.MAIN;
        private boolean swingStarted;
        private boolean lanceHolding;
        private boolean lanceUsing;
        private boolean lanceCharging;
        private boolean lanceJabbing;
        private boolean lanceLunging;
        private boolean lanceRiding;
        private boolean lanceRidingCharge;
        private boolean lanceFallFlyingCharge;
        private ActionId requestedEmote;
        private String rawCustomAnimation;
        private final EnumSet<ArmorSlot> equippedArmor = EnumSet.noneOf(ArmorSlot.class);
        private final Set<ActionId> activeCompatActions = new LinkedHashSet<>();
        private boolean taczOwnsFirstPerson;
        private ActionFormatKind formatKind = ActionFormatKind.YSM;
        private Predicate<String> molangEvaluator;
        private Predicate<String> scriptEvaluator;

        private Builder() {
        }

        /**
         * Sets the frame's locomotion snapshot (required).
         *
         * @param snapshot the snapshot
         * @return this builder
         */
        public Builder locomotionSnapshot(LocomotionSnapshot snapshot) {
            this.locomotionSnapshot = Objects.requireNonNull(snapshot, "locomotionSnapshot");
            return this;
        }

        /**
         * Sets whether this is a headless preview frame.
         *
         * @param preview the flag
         * @return this builder
         */
        public Builder preview(boolean preview) {
            this.preview = preview;
            return this;
        }

        /**
         * Sets whether parcool owns the body this frame.
         *
         * @param parcooling the flag
         * @return this builder
         */
        public Builder parcooling(boolean parcooling) {
            this.parcooling = parcooling;
            return this;
        }

        /**
         * Sets whether the actor stands on a contraption.
         *
         * @param onCreateContraption the flag
         * @return this builder
         */
        public Builder onCreateContraption(boolean onCreateContraption) {
            this.onCreateContraption = onCreateContraption;
            return this;
        }

        /**
         * Sets the vehicle kind used to pick the riding action.
         *
         * @param ridingKind the vehicle kind, may be {@code null}
         * @return this builder
         */
        public Builder ridingKind(VehicleKind ridingKind) {
            this.ridingKind = ridingKind;
            return this;
        }

        /**
         * Sets whether the actor carries another entity.
         *
         * @param carryingEntity the flag
         * @return this builder
         */
        public Builder carryingEntity(boolean carryingEntity) {
            this.carryingEntity = carryingEntity;
            return this;
        }

        /**
         * Sets whether the actor sleeps.
         *
         * @param sleeping the flag
         * @return this builder
         */
        public Builder sleeping(boolean sleeping) {
            this.sleeping = sleeping;
            return this;
        }

        /**
         * Sets the main-hand item state.
         *
         * @param mainHand the state, {@code null} means empty hand
         * @return this builder
         */
        public Builder mainHand(ItemState mainHand) {
            this.mainHand = mainHand == null ? ItemState.EMPTY : mainHand;
            return this;
        }

        /**
         * Sets the off-hand item state.
         *
         * @param offHand the state, {@code null} means empty hand
         * @return this builder
         */
        public Builder offHand(ItemState offHand) {
            this.offHand = offHand == null ? ItemState.EMPTY : offHand;
            return this;
        }

        /**
         * Sets whether the actor uses an item.
         *
         * @param usingItem the flag
         * @return this builder
         */
        public Builder usingItem(boolean usingItem) {
            this.usingItem = usingItem;
            return this;
        }

        /**
         * Sets the hand that uses an item.
         *
         * @param usedHand the hand, {@code null} means {@link Hand#MAIN}
         * @return this builder
         */
        public Builder usedHand(Hand usedHand) {
            this.usedHand = usedHand == null ? Hand.MAIN : usedHand;
            return this;
        }

        /**
         * Sets how many ticks the item has been in use (clamped to zero).
         *
         * @param ticksUsingItem the tick count
         * @return this builder
         */
        public Builder ticksUsingItem(int ticksUsingItem) {
            this.ticksUsingItem = ticksUsingItem;
            return this;
        }

        /**
         * Sets whether the actor swings.
         *
         * @param swinging the flag
         * @return this builder
         */
        public Builder swinging(boolean swinging) {
            this.swinging = swinging;
            return this;
        }

        /**
         * Sets the hand that swings.
         *
         * @param swingingHand the hand, {@code null} means {@link Hand#MAIN}
         * @return this builder
         */
        public Builder swingingHand(Hand swingingHand) {
            this.swingingHand = swingingHand == null ? Hand.MAIN : swingingHand;
            return this;
        }

        /**
         * Sets whether the current swing started this frame.
         *
         * @param swingStarted the flag
         * @return this builder
         */
        public Builder swingStarted(boolean swingStarted) {
            this.swingStarted = swingStarted;
            return this;
        }

        /**
         * Sets whether a lance is held.
         *
         * @param lanceHolding the flag
         * @return this builder
         */
        public Builder lanceHolding(boolean lanceHolding) {
            this.lanceHolding = lanceHolding;
            return this;
        }

        /**
         * Sets whether a lance is in use.
         *
         * @param lanceUsing the flag
         * @return this builder
         */
        public Builder lanceUsing(boolean lanceUsing) {
            this.lanceUsing = lanceUsing;
            return this;
        }

        /**
         * Sets whether a lance is charging.
         *
         * @param lanceCharging the flag
         * @return this builder
         */
        public Builder lanceCharging(boolean lanceCharging) {
            this.lanceCharging = lanceCharging;
            return this;
        }

        /**
         * Sets whether a lance is jabbing.
         *
         * @param lanceJabbing the flag
         * @return this builder
         */
        public Builder lanceJabbing(boolean lanceJabbing) {
            this.lanceJabbing = lanceJabbing;
            return this;
        }

        /**
         * Sets whether a lance is lunging.
         *
         * @param lanceLunging the flag
         * @return this builder
         */
        public Builder lanceLunging(boolean lanceLunging) {
            this.lanceLunging = lanceLunging;
            return this;
        }

        /**
         * Sets whether a lance is held while riding.
         *
         * @param lanceRiding the flag
         * @return this builder
         */
        public Builder lanceRiding(boolean lanceRiding) {
            this.lanceRiding = lanceRiding;
            return this;
        }

        /**
         * Sets whether a lance charges while riding.
         *
         * @param lanceRidingCharge the flag
         * @return this builder
         */
        public Builder lanceRidingCharge(boolean lanceRidingCharge) {
            this.lanceRidingCharge = lanceRidingCharge;
            return this;
        }

        /**
         * Sets whether a lance charges while gliding.
         *
         * @param lanceFallFlyingCharge the flag
         * @return this builder
         */
        public Builder lanceFallFlyingCharge(boolean lanceFallFlyingCharge) {
            this.lanceFallFlyingCharge = lanceFallFlyingCharge;
            return this;
        }

        /**
         * Sets the emote requested this frame.
         *
         * @param requestedEmote the emote action, may be {@code null}
         * @return this builder
         */
        public Builder requestedEmote(ActionId requestedEmote) {
            this.requestedEmote = requestedEmote;
            return this;
        }

        /**
         * Sets the raw custom-animation request of this frame.
         *
         * @param rawCustomAnimation the raw request, may be {@code null}
         * @return this builder
         */
        public Builder rawCustomAnimation(String rawCustomAnimation) {
            this.rawCustomAnimation = rawCustomAnimation;
            return this;
        }

        /**
         * Adds one equipped armor slot; {@code null} is ignored.
         *
         * @param slot the slot
         * @return this builder
         */
        public Builder equippedArmor(ArmorSlot slot) {
            if (slot != null) {
                this.equippedArmor.add(slot);
            }
            return this;
        }

        /**
         * Replaces the equipped armor slots.
         *
         * @param slots the slots, {@code null} clears them
         * @return this builder
         */
        public Builder equippedArmor(Set<ArmorSlot> slots) {
            this.equippedArmor.clear();
            if (slots != null) {
                this.equippedArmor.addAll(slots);
            }
            return this;
        }

        /**
         * Adds one active compat action; {@code null} is ignored.
         *
         * @param compatActionId the compat action
         * @return this builder
         */
        public Builder activeCompatAction(ActionId compatActionId) {
            if (compatActionId != null) {
                this.activeCompatActions.add(compatActionId);
            }
            return this;
        }

        /**
         * Sets whether the TACZ compat mod owns the first-person view.
         *
         * @param taczOwnsFirstPerson the flag
         * @return this builder
         */
        public Builder taczOwnsFirstPerson(boolean taczOwnsFirstPerson) {
            this.taczOwnsFirstPerson = taczOwnsFirstPerson;
            return this;
        }

        /**
         * Sets the binder family of the evaluated model.
         *
         * @param formatKind the format, {@code null} means {@link ActionFormatKind#YSM}
         * @return this builder
         */
        public Builder formatKind(ActionFormatKind formatKind) {
            this.formatKind = formatKind == null ? ActionFormatKind.YSM : formatKind;
            return this;
        }

        /**
         * Sets the Molang predicate evaluator.
         *
         * @param molangEvaluator the evaluator, may be {@code null}
         * @return this builder
         */
        public Builder molangEvaluator(Predicate<String> molangEvaluator) {
            this.molangEvaluator = molangEvaluator;
            return this;
        }

        /**
         * Sets the script signal evaluator.
         *
         * @param scriptEvaluator the evaluator, may be {@code null}
         * @return this builder
         */
        public Builder scriptEvaluator(Predicate<String> scriptEvaluator) {
            this.scriptEvaluator = scriptEvaluator;
            return this;
        }

        /**
         * Builds the immutable context.
         *
         * @return the context
         */
        public ActionContext build() {
            return new ActionContext(this);
        }
    }
}
