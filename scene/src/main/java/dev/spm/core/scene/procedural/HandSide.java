package dev.spm.core.scene.procedural;

/**
 * Physical arm side used by {@link ProceduralPoseInput} to name the active use / swing hand
 * without depending on the host's arm/hand enums.
 *
 * <p>The host adapter maps {@code InteractionHand.MAIN_HAND}/{@code OFF_HAND} to
 * {@link #LEFT}/{@link #RIGHT} through {@code Player.getMainArm()} before building the input.</p>
 */
public enum HandSide {
    /** No active hand. */
    NONE,
    LEFT,
    RIGHT;

    /** Opposite arm, or {@link #NONE} for {@link #NONE}. */
    public HandSide opposite() {
        return switch (this) {
            case LEFT -> RIGHT;
            case RIGHT -> LEFT;
            case NONE -> NONE;
        };
    }
}

