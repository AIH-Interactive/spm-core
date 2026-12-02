package dev.spm.core.api.action;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Immutable index of clip names provided by the Host's built-in engine action library
 * (Tier 2 in {@link ActionResolver}).
 *
 * <p>Only clip names are stored here; clip keyframes and Molang scripts stay in the Host.
 * Third-person and first-person library tables are strictly separated.
 */
public final class EngineActionLibrary {
    private static final EngineActionLibrary EMPTY = new EngineActionLibrary(Map.of(), Map.of());

    private final Map<ActionId, String> thirdPerson;
    private final Map<ActionId, String> firstPerson;

    private EngineActionLibrary(Map<ActionId, String> thirdPerson, Map<ActionId, String> firstPerson) {
        this.thirdPerson = Map.copyOf(thirdPerson);
        this.firstPerson = Map.copyOf(firstPerson);
    }

    /**
     * Returns an empty engine library (Tier 2 never matches).
     *
     * @return empty library
     */
    public static EngineActionLibrary empty() {
        return EMPTY;
    }

    /**
     * Creates a library from explicit third-person and first-person clip maps.
     *
     * @param thirdPerson third-person clip names by action ID
     * @param firstPerson first-person clip names by action ID
     * @return immutable library
     */
    public static EngineActionLibrary of(Map<ActionId, String> thirdPerson, Map<ActionId, String> firstPerson) {
        Builder builder = builder();
        if (thirdPerson != null) {
            for (Map.Entry<ActionId, String> entry : thirdPerson.entrySet()) {
                builder.thirdPerson(entry.getKey(), entry.getValue());
            }
        }
        if (firstPerson != null) {
            for (Map.Entry<ActionId, String> entry : firstPerson.entrySet()) {
                builder.firstPerson(entry.getKey(), entry.getValue());
            }
        }
        return builder.build();
    }

    /**
     * Starts building an {@link EngineActionLibrary}.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Looks up the library clip name for an action in one perspective.
     *
     * @param id semantic action
     * @param perspective perspective
     * @return the clip name, or empty if the library does not supply one
     */
    public Optional<String> clipName(ActionId id, ActionPerspective perspective) {
        if (id == null || perspective == null) {
            return Optional.empty();
        }
        Map<ActionId, String> map = perspective == ActionPerspective.FIRST_PERSON ? firstPerson : thirdPerson;
        return Optional.ofNullable(map.get(id));
    }

    /**
     * Returns all clip mappings for a perspective.
     *
     * @param perspective perspective
     * @return immutable map
     */
    public Map<ActionId, String> clips(ActionPerspective perspective) {
        return perspective == ActionPerspective.FIRST_PERSON ? firstPerson : thirdPerson;
    }

    /** Builder for {@link EngineActionLibrary}. */
    public static final class Builder {
        private final Map<ActionId, String> thirdPerson = new HashMap<>();
        private final Map<ActionId, String> firstPerson = new HashMap<>();

        private Builder() {
        }

        /**
         * Registers a third-person library clip name.
         *
         * @param id semantic action
         * @param clipName library clip name
         * @return this builder
         */
        public Builder thirdPerson(ActionId id, String clipName) {
            validate(id, clipName);
            thirdPerson.put(id, clipName);
            return this;
        }

        /**
         * Registers a first-person library clip name.
         *
         * @param id semantic action
         * @param clipName library clip name
         * @return this builder
         */
        public Builder firstPerson(ActionId id, String clipName) {
            validate(id, clipName);
            firstPerson.put(id, clipName);
            return this;
        }

        private static void validate(ActionId id, String clipName) {
            if (id == null || clipName == null || clipName.isEmpty()) {
                throw new IllegalArgumentException("engine library entry requires non-null id and non-empty clipName");
            }
        }

        /**
         * Builds the immutable library.
         *
         * @return the library
         */
        public EngineActionLibrary build() {
            return new EngineActionLibrary(thirdPerson, firstPerson);
        }
    }
}
