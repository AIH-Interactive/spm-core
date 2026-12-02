package dev.spm.core.api.action;

/**
 * How a resolved clip is played.
 *
 * <p>Durations never appear in an action descriptor: the length is always the clip's own length,
 * so the same action plays correctly on every model.
 */
public enum PlayMode {
    /** Play once, then release the channel. */
    ONCE,
    /** Loop until deselected. */
    LOOP,
    /** Play once and hold the last frame until deselected. */
    HOLD_LAST,
    /** Use whatever loop mode the clip itself declares. */
    CLIP_DEFAULT
}
