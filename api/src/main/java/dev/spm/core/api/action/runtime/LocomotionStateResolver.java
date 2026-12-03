package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionId;

/**
 * Pure mapping from {@link LocomotionSnapshot} to the single authoritative {@link LocomotionState}.
 *
 * <p>Sampling the live entity stays in the Host; this class only owns the decision table, so the
 * exact same rules can be replayed headlessly in matrix / parity tests and shared by every consumer
 * (state machine, Molang bindings, vanilla-pose fallback).
 */
public final class LocomotionStateResolver {

    /**
     * Vertical speed below which an airborne, horizontally moving entity is treated as a real fall
     * rather than a leaked {@code onGround=false} frame.
     *
     * <p>Stepping onto a slab or slope, or a server re-prediction, flips {@code onGround} to false
     * for a single frame while the player still walks. That used to satisfy the airborne branch and
     * play the whole {@code jump} clip (0.75 s loop, 15 bones) plus set {@code v.anim_jump}, which
     * then drove authored {@code parallel_5} jump-buffer states — the "walking randomly plays an
     * unrelated animation" report. A genuine take-off climbs; a genuine fall reaches a clearly
     * negative vertical speed. The gap between them keeps walking on WALK.
     */
    private static final float TAKEOFF_VERTICAL_SPEED = 0.15f;

    private static final float FALL_VERTICAL_SPEED = 0.5f;

    /** Below this horizontal speed the run clip reads as running in place; fall back to walk. */
    private static final float RUN_MIN_SPEED = 2.5f;

    private static final float LADDER_STILLNESS_SPEED = 0.01f;

    private LocomotionStateResolver() {
    }

    /**
     * Maps a snapshot to its base state. Pure function: RIDE suppresses every other state first,
     * matching the historical "riding means no action" priority.
     *
     * @param state the frame snapshot
     * @return the authoritative base state
     */
    public static LocomotionState resolveState(LocomotionSnapshot state) {
        if (state.riding()) {
            return LocomotionState.RIDE;
        }
        if (state.deadOrDying()) {
            return LocomotionState.DEATH;
        }
        if (state.riptide()) {
            return LocomotionState.RIPTIDE;
        }
        if (state.sleeping()) {
            return LocomotionState.SLEEP;
        }
        if (state.swimming()) {
            return LocomotionState.SWIM;
        }
        if (state.swimmingPose() && state.moving()) {
            return LocomotionState.CLIMB;
        }
        if (state.swimmingPose()) {
            return LocomotionState.CLIMBING;
        }
        if (state.onClimbable()) {
            if (state.verticalSpeed() > LADDER_STILLNESS_SPEED) {
                return LocomotionState.LADDER_UP;
            }
            if (state.verticalSpeed() < -LADDER_STILLNESS_SPEED) {
                return LocomotionState.LADDER_DOWN;
            }
            return LocomotionState.LADDER_STILLNESS;
        }
        if (state.elytraFlying()) {
            return LocomotionState.ELYTRA_FLY;
        }
        if (state.flying()) {
            return LocomotionState.FLY;
        }
        if (state.inWater() && !state.onGround()) {
            return LocomotionState.SWIM_STAND;
        }
        if (state.attacked()) {
            return LocomotionState.ATTACKED;
        }
        if (!state.onGround() && !state.inWater()) {
            // Only a take-off (climbing) or a real fall may claim the JUMP state. A single leaked
            // onGround=false frame while walking keeps WALK: returning IDLE here would be worse,
            // because authored idle controllers then re-roll their random pose and lock a 10-16 s
            // idle clip onto a walking player.
            boolean takeOff = state.verticalSpeed() > TAKEOFF_VERTICAL_SPEED;
            boolean falling = state.verticalSpeed() < -FALL_VERTICAL_SPEED;
            if (state.airborneJumpLatched() || takeOff || falling || !state.moving()) {
                return LocomotionState.JUMP;
            }
            // Leaked airborne frame while moving: keep the ground gait the player is actually in.
            // Falling through to the onGround-gated branches below would return IDLE, which makes
            // authored idle controllers re-roll and lock a long idle clip onto a moving player.
            if (state.crouching()) {
                return LocomotionState.SNEAK;
            }
            if (isRunning(state)) {
                return LocomotionState.RUN;
            }
            return LocomotionState.WALK;
        }
        if (state.onGround() && state.crouching() && state.moving()) {
            return LocomotionState.SNEAK;
        }
        if (state.onGround() && state.crouching()) {
            return LocomotionState.SNEAKING;
        }
        if (state.onGround() && state.moving() && isRunning(state)) {
            return LocomotionState.RUN;
        }
        if (state.onGround() && state.moving()) {
            // Coasting: the movement keys are already released but the entity still slides. Entering
            // WALK here restarts the walk clip (and its arm channel) while the player is stopping,
            // which is what read as the model waving twice when a sprint ended. Keep the run pose
            // until the slide ends, then drop straight to IDLE.
            if (!state.movementInput() && state.coastingFromRun()) {
                return LocomotionState.RUN;
            }
            return LocomotionState.WALK;
        }
        return LocomotionState.IDLE;
    }

    /**
     * Sprint flag plus a sanity check on the actual speed: releasing sprint keeps the flag for a
     * moment while the player is already down to walking pace, and playing the run clip at 0.8 b/s
     * reads as running in place (and makes RUN/WALK flicker at the tail of every stop). A snapshot
     * without speed information (hand-built in tests, or a tracker that has not sampled yet) is
     * trusted as-is.
     */
    private static boolean isRunning(LocomotionSnapshot state) {
        return state.sprinting() && (state.groundSpeed() <= 0.0f || state.groundSpeed() > RUN_MIN_SPEED);
    }

    /**
     * Maps a base state onto its semantic action ID.
     *
     * @param state the base state, may be {@code null}
     * @return the semantic action ID, or {@code null} for {@code null} / {@link LocomotionState#NONE}
     */
    public static ActionId toActionId(LocomotionState state) {
        return state == null ? null : state.toActionId();
    }

    /**
     * Derives the semantic action ID straight from a snapshot.
     *
     * @param state the frame snapshot
     * @return the semantic action ID, or {@code null} when the snapshot resolves to no action
     */
    public static ActionId resolveActionId(LocomotionSnapshot state) {
        return toActionId(resolveState(state));
    }
}
