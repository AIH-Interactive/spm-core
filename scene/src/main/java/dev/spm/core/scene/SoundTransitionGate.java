package dev.spm.core.scene;

/**
 * Rising-edge gate for state-level controller {@code sound_effects}.
 * <p>
 * The reference runtime fires a state's {@code sound_effects} only from
 * {@code BedrockAnimationController.transition} (BedrockAnimationController.java:262-285), which runs
 * solely on a real state change: the update loop refuses to select a transition whose target is the
 * state already visited in that update ({@code skipPathSet}, BedrockAnimationController.java:251-253),
 * and the same method stops every sound the controller started before playing the entering state's
 * effects (line 266). So "entering the same state twice" is a rising-edge event, and leaving a state
 * that owns running sounds must stop them even when the target state has none.
 * <p>
 * The gate is per-owner candidate state: {@link PoseClipExecution#copy()} copies it, so a rejected or
 * cancelled frame publishes neither the gate nor the effects it produced.
 */
final class SoundTransitionGate {
    /** State whose state-level sounds are currently playing, or null when none are. */
    private String sounding;

    void copyFrom(SoundTransitionGate source) { sounding = source.sounding; }

    /** Records {@code state} as sounding; false means this is a plain re-entry and must not refire. */
    boolean enter(String state) {
        if (state.equals(sounding)) return false;
        sounding = state;
        return true;
    }

    /** Clears the sounding state; true means the leaving state still owned sounds that must stop. */
    boolean exit() {
        boolean stop = sounding != null;
        sounding = null;
        return stop;
    }

    /** Diagnostic view of the tracked state for tests and snapshots. */
    String sounding() { return sounding; }
}
