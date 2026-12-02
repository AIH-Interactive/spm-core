package dev.spm.core.api.action;

import java.util.List;
import java.util.Optional;

/**
 * Result of resolving a semantic {@link ActionId} for one model and perspective.
 *
 * <p><strong>Boundary (§2.2):</strong> the resolver returns <em>only</em> a clip name, never a
 * decoded clip object. The Host looks up the actual {@code ClipSpec} locally by name when
 * {@link #source()} is {@link ActionResolutionSource#MODEL} or
 * {@link ActionResolutionSource#ENGINE_LIBRARY}; for {@link ActionResolutionSource#VANILLA_HUMANOID}
 * and {@link ActionResolutionSource#UNAVAILABLE}, {@link #clipName()} is {@code null}.
 *
 * @param clipName resolved clip name, or {@code null} for vanilla/unavailable
 * @param source which tier satisfied the request
 * @param fallbackPath ordered trace of candidates attempted during resolution
 */
public record ResolvedClipName(
        String clipName,
        ActionResolutionSource source,
        List<String> fallbackPath) {
    /**
     * Validates invariants between {@code source} and {@code clipName}, and freezes {@code fallbackPath}.
     *
     * @param clipName clip name or {@code null}
     * @param source resolution source
     * @param fallbackPath ordered candidate trace
     */
    public ResolvedClipName {
        if (source == null) {
            throw new IllegalArgumentException("source must not be null");
        }
        if ((source == ActionResolutionSource.MODEL || source == ActionResolutionSource.ENGINE_LIBRARY)
                && (clipName == null || clipName.isEmpty())) {
            throw new IllegalArgumentException(source + " resolution must carry a non-empty clipName");
        }
        if ((source == ActionResolutionSource.VANILLA_HUMANOID || source == ActionResolutionSource.UNAVAILABLE)
                && clipName != null) {
            throw new IllegalArgumentException(source + " resolution must not carry a clipName");
        }
        fallbackPath = fallbackPath == null ? List.of() : List.copyOf(fallbackPath);
    }

    /**
     * Returns the clip name as an {@link Optional}.
     *
     * @return present for {@code MODEL} and {@code ENGINE_LIBRARY}, empty otherwise
     */
    public Optional<String> clipNameOptional() {
        return Optional.ofNullable(clipName);
    }

    /**
     * Tests whether the action can be played in some way (clip or vanilla pose).
     *
     * @return {@code true} when {@link #source()} is not {@link ActionResolutionSource#UNAVAILABLE}
     */
    public boolean isAvailable() {
        return source != ActionResolutionSource.UNAVAILABLE;
    }

    /**
     * Tests whether resolution produced an actual clip name rather than procedural fallback or none.
     *
     * @return {@code true} for {@link ActionResolutionSource#MODEL} and {@link ActionResolutionSource#ENGINE_LIBRARY}
     */
    public boolean hasClip() {
        return source == ActionResolutionSource.MODEL || source == ActionResolutionSource.ENGINE_LIBRARY;
    }
}
