package dev.spm.core.scene.procedural;

/**
 * Host-classified spear state carried through {@link ProceduralPoseInput} for diagnostics.
 *
 * <p>The solver derives the authoritative branch from the held item kind plus the active
 * use / swing hand, and writes the resolved value to {@link ProceduralPoseOutput#spearState()}.
 * The input value is advisory: hosts that classify spear state one tick earlier (for example
 * from a network packet) can record it without changing the pose math.</p>
 */
public enum SpearState {
    /** No spear involved. */
    NONE,
    /** Spear held passively in the hand. */
    HOLD,
    /** Spear raised for use (charge / target). */
    USE,
    /** Spear thrust during a swing. */
    THRUST
}
