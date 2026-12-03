package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionId;

/**
 * Single authoritative base-locomotion state of an actor.
 *
 * <p>Removes the historical double-track base-state judgement: every consumer (the action state
 * machine, {@code ctrl.*} Molang bindings, the vanilla-pose fallback and compat extensions) must
 * derive the same {@link LocomotionState} from the same {@link LocomotionSnapshot} instead of
 * re-deciding it from the live entity.
 *
 * <p>{@link #animationName()} stays byte-identical to the historical animation names
 * ({@code "death"} / {@code "run"} …) so that animation resources, {@code ctrl.*} Molang variables
 * and the Host animation registry keep working unchanged.
 */
public enum LocomotionState {

    /** No action (preview entity / parcool / missing entity); equals the historical empty string. */
    NONE(""),

    DEATH("death"),
    RIPTIDE("riptide"),
    SLEEP("sleep"),
    SWIM("swim"),
    CLIMB("climb"),
    CLIMBING("climbing"),
    LADDER_UP("ladder_up"),
    LADDER_STILLNESS("ladder_stillness"),
    LADDER_DOWN("ladder_down"),
    FLY("fly"),
    ELYTRA_FLY("elytra_fly"),
    SWIM_STAND("swim_stand"),
    ATTACKED("attacked"),
    JUMP("jump"),
    SNEAK("sneak"),
    SNEAKING("sneaking"),
    RUN("run"),
    WALK("walk"),
    IDLE("idle"),
    /** Riding a living vehicle. */
    RIDE("ride");

    private final String animationName;

    LocomotionState(String animationName) {
        this.animationName = animationName;
    }

    /**
     * Returns the historical animation / Molang state name; {@link #NONE} yields the empty string.
     *
     * @return the animation name
     */
    public String animationName() {
        return this.animationName;
    }

    /**
     * Tests whether this is the empty placeholder state.
     *
     * @return {@code true} for {@link #NONE}
     */
    public boolean isEmpty() {
        return this == NONE;
    }

    /**
     * Maps this state onto its stable semantic action ID; {@link #NONE} has no action and yields
     * {@code null}.
     *
     * @return the semantic action ID, or {@code null} for {@link #NONE}
     */
    public ActionId toActionId() {
        return this == NONE ? null : ActionId.of(ActionId.NAMESPACE + this.animationName);
    }

    /**
     * Resolves a base state from a semantic action ID. Unknown IDs and variant IDs
     * ({@code action.item_hold:sword} and the like) map to {@link #NONE}.
     *
     * @param actionId the semantic action ID, may be {@code null}
     * @return the matching base state, or {@link #NONE}
     */
    public static LocomotionState fromActionId(ActionId actionId) {
        if (actionId == null || actionId.variant().isPresent()) {
            return NONE;
        }
        return fromName(actionId.base());
    }

    /**
     * Resolves a base state from its historical animation name. Unknown or empty names map to
     * {@link #NONE}; states such as {@code "ride"} that were never registered in the Host Molang
     * bindings are therefore safe to read.
     *
     * @param animationName the animation name, may be {@code null}
     * @return the matching base state, or {@link #NONE}
     */
    public static LocomotionState fromName(String animationName) {
        if (animationName == null || animationName.isEmpty()) {
            return NONE;
        }
        for (LocomotionState state : values()) {
            if (state.animationName.equals(animationName)) {
                return state;
            }
        }
        return NONE;
    }
}
