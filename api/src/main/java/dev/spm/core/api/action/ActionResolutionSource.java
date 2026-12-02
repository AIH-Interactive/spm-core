package dev.spm.core.api.action;

/** Which tier of the three-tier fallback produced a resolution. */
public enum ActionResolutionSource {
    /** The model's own clip, bound explicitly, by convention name or by a regex rule. */
    MODEL,
    /** A clip from the engine's built-in action library supplied by the Host. */
    ENGINE_LIBRARY,
    /** No clip; the Host's procedural vanilla humanoid pose covers the action. */
    VANILLA_HUMANOID,
    /** Nothing can play this action on this model in this perspective. */
    UNAVAILABLE
}
