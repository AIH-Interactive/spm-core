package dev.spm.core.api.action;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable model-side mapping from semantic {@link ActionId}s to clip names on a single model.
 *
 * <p>Matching follows a strict three-step order for the requested {@link ActionPerspective}:
 * <ol>
 *   <li>Explicit bindings declared by the model (for example {@code ysm.json}
 *       {@code action_bindings}).</li>
 *   <li>Ordered format convention clip names.</li>
 *   <li>Ordered regex rules scanned deterministically over the model's clip inventory.</li>
 * </ol>
 *
 * <p>Third-person and first-person clip namespaces are kept strictly separate: a third-person
 * clip is never returned for {@link ActionPerspective#FIRST_PERSON} and vice versa.
 */
public final class ActionBindingTable {
    /** How a model clip was matched. */
    public enum MatchKind {
        EXPLICIT,
        CONVENTION,
        REGEX
    }

    /**
     * A regex rule matching a model clip name to a semantic action in one perspective.
     *
     * @param actionId the target action
     * @param perspective the perspective whose clips are scanned
     * @param pattern the compiled pattern tested against clip names
     * @param description short diagnostic label for reports
     */
    public record RegexRule(
            ActionId actionId,
            ActionPerspective perspective,
            Pattern pattern,
            String description) {
        /**
         * Validates the rule fields.
         *
         * @param actionId target action
         * @param perspective perspective
         * @param pattern regex pattern
         * @param description diagnostic description
         */
        public RegexRule {
            if (actionId == null || perspective == null || pattern == null) {
                throw new IllegalArgumentException("regex rule fields must not be null");
            }
            if (description == null || description.isEmpty()) {
                description = pattern.pattern();
            }
        }
    }

    /**
     * Result of matching an action inside a model's binding table.
     *
     * @param clipName the matched model clip name
     * @param kind which precedence step matched
     * @param detail diagnostic note explaining why it matched
     */
    public record BindingMatch(String clipName, MatchKind kind, String detail) {
        /** Validates match fields. */
        public BindingMatch {
            if (clipName == null || clipName.isEmpty() || kind == null) {
                throw new IllegalArgumentException("binding match requires non-empty clipName and kind");
            }
        }
    }

    private static final ActionBindingTable EMPTY = builder().build();

    private final boolean checkInventory;
    private final Set<String> thirdPersonClips;
    private final Set<String> firstPersonClips;
    private final Map<ActionId, String> explicitThirdPerson;
    private final Map<ActionId, String> explicitFirstPerson;
    private final Map<ActionId, List<String>> conventionThirdPerson;
    private final Map<ActionId, List<String>> conventionFirstPerson;
    private final List<RegexRule> regexRules;

    private ActionBindingTable(Builder builder) {
        this.checkInventory = builder.checkInventory;
        this.thirdPersonClips = Collections.unmodifiableSet(new LinkedHashSet<>(builder.thirdPersonClips));
        this.firstPersonClips = Collections.unmodifiableSet(new LinkedHashSet<>(builder.firstPersonClips));
        this.explicitThirdPerson = Map.copyOf(builder.explicitThirdPerson);
        this.explicitFirstPerson = Map.copyOf(builder.explicitFirstPerson);
        this.conventionThirdPerson = freezeLists(builder.conventionThirdPerson);
        this.conventionFirstPerson = freezeLists(builder.conventionFirstPerson);
        this.regexRules = List.copyOf(builder.regexRules);
    }

    private static Map<ActionId, List<String>> freezeLists(Map<ActionId, List<String>> source) {
        Map<ActionId, List<String>> copy = new HashMap<>(source.size());
        for (Map.Entry<ActionId, List<String>> entry : source.entrySet()) {
            copy.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    /**
     * Returns an empty binding table with no clips and no rules.
     *
     * @return the empty table
     */
    public static ActionBindingTable empty() {
        return EMPTY;
    }

    /**
     * Starts building a new binding table.
     *
     * @return a fresh builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Tests whether the model explicitly declared a binding for this action in either perspective.
     *
     * @param id the action ID
     * @return {@code true} if explicitly declared
     */
    public boolean declared(ActionId id) {
        return id != null && (explicitThirdPerson.containsKey(id) || explicitFirstPerson.containsKey(id));
    }

    /**
     * Tests whether the model explicitly declared a binding for this action in one perspective.
     *
     * @param id the action ID
     * @param perspective the perspective
     * @return {@code true} if explicitly declared for that perspective
     */
    public boolean declared(ActionId id, ActionPerspective perspective) {
        if (id == null || perspective == null) {
            return false;
        }
        return explicitMap(perspective).containsKey(id);
    }

    /**
     * Returns the explicitly declared clip name, if any.
     *
     * @param id the action ID
     * @param perspective the perspective
     * @return the explicit clip name
     */
    public Optional<String> explicit(ActionId id, ActionPerspective perspective) {
        if (id == null || perspective == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(explicitMap(perspective).get(id));
    }

    /**
     * Resolves an action against this model's explicit map, convention names and regex rules.
     *
     * @param id the action ID
     * @param perspective which perspective to resolve for
     * @return the matched clip and match metadata, or empty if the model has no clip for it
     */
    public Optional<BindingMatch> match(ActionId id, ActionPerspective perspective) {
        if (id == null || perspective == null) {
            return Optional.empty();
        }
        Set<String> clips = clips(perspective);
        String explicitClip = explicitMap(perspective).get(id);
        if (explicitClip != null && hasClip(clips, explicitClip)) {
            return Optional.of(new BindingMatch(explicitClip, MatchKind.EXPLICIT, "explicit:" + explicitClip));
        }
        List<String> conventions = conventionMap(perspective).get(id);
        if (conventions != null) {
            for (String candidate : conventions) {
                if (hasClip(clips, candidate)) {
                    return Optional.of(new BindingMatch(candidate, MatchKind.CONVENTION, "convention:" + candidate));
                }
            }
        }
        if (!clips.isEmpty()) {
            for (RegexRule rule : regexRules) {
                if (rule.perspective() != perspective || !rule.actionId().equals(id)) {
                    continue;
                }
                for (String clip : clips) {
                    if (rule.pattern().matcher(clip).matches()) {
                        return Optional.of(new BindingMatch(clip, MatchKind.REGEX, "regex:" + rule.description()));
                    }
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Convenience wrapper returning only the matched clip name.
     *
     * @param id the action ID
     * @param perspective the perspective
     * @return the clip name, or empty
     */
    public Optional<String> resolveClip(ActionId id, ActionPerspective perspective) {
        return match(id, perspective).map(BindingMatch::clipName);
    }

    /**
     * Returns a diagnostic explanation if an explicit binding exists whose clip is absent from
     * the model's clip inventory.
     *
     * @param id the action ID
     * @param perspective the perspective
     * @return the missing explicit clip note, or empty
     */
    public Optional<String> missingExplicitNote(ActionId id, ActionPerspective perspective) {
        if (!checkInventory || id == null || perspective == null) {
            return Optional.empty();
        }
        String explicitClip = explicitMap(perspective).get(id);
        if (explicitClip != null && !clips(perspective).contains(explicitClip)) {
            return Optional.of("explicit clip '" + explicitClip + "' missing in model " + perspective.name().toLowerCase(java.util.Locale.ROOT));
        }
        return Optional.empty();
    }

    /**
     * Returns the immutable set of third-person clip names known for this model.
     *
     * @return third-person clips
     */
    public Set<String> thirdPersonClips() {
        return thirdPersonClips;
    }

    /**
     * Returns the immutable set of first-person clip names known for this model.
     *
     * @return first-person clips
     */
    public Set<String> firstPersonClips() {
        return firstPersonClips;
    }

    /**
     * Returns the explicit bindings map for a perspective.
     *
     * @param perspective the perspective
     * @return immutable map
     */
    public Map<ActionId, String> explicitBindings(ActionPerspective perspective) {
        return perspective == ActionPerspective.FIRST_PERSON ? explicitFirstPerson : explicitThirdPerson;
    }

    /**
     * Returns the ordered regex rules.
     *
     * @return immutable list
     */
    public List<RegexRule> regexRules() {
        return regexRules;
    }

    private boolean hasClip(Set<String> clips, String clipName) {
        return !checkInventory || clips.contains(clipName);
    }

    private Set<String> clips(ActionPerspective perspective) {
        return perspective == ActionPerspective.FIRST_PERSON ? firstPersonClips : thirdPersonClips;
    }

    private Map<ActionId, String> explicitMap(ActionPerspective perspective) {
        return perspective == ActionPerspective.FIRST_PERSON ? explicitFirstPerson : explicitThirdPerson;
    }

    private Map<ActionId, List<String>> conventionMap(ActionPerspective perspective) {
        return perspective == ActionPerspective.FIRST_PERSON ? conventionFirstPerson : conventionThirdPerson;
    }

    /** Builder for {@link ActionBindingTable}. */
    public static final class Builder {
        private boolean checkInventory = true;
        private final Set<String> thirdPersonClips = new LinkedHashSet<>();
        private final Set<String> firstPersonClips = new LinkedHashSet<>();
        private final Map<ActionId, String> explicitThirdPerson = new HashMap<>();
        private final Map<ActionId, String> explicitFirstPerson = new HashMap<>();
        private final Map<ActionId, List<String>> conventionThirdPerson = new HashMap<>();
        private final Map<ActionId, List<String>> conventionFirstPerson = new HashMap<>();
        private final java.util.ArrayList<RegexRule> regexRules = new java.util.ArrayList<>();

        private Builder() {
        }

        /**
         * Controls whether explicit bindings must appear in the model's clip inventory to match.
         * Default is {@code true}. Set {@code false} only for abstract binding tables that do not
         * carry a clip inventory.
         *
         * @param checkInventory whether to verify clip presence
         * @return this builder
         */
        public Builder checkInventory(boolean checkInventory) {
            this.checkInventory = checkInventory;
            return this;
        }

        /**
         * Adds third-person clip names present in the model.
         *
         * @param clips clip names
         * @return this builder
         */
        public Builder thirdPersonClips(Collection<String> clips) {
            if (clips != null) {
                for (String clip : clips) {
                    if (clip != null && !clip.isEmpty()) {
                        this.thirdPersonClips.add(clip);
                    }
                }
            }
            return this;
        }

        /**
         * Adds first-person clip names present in the model.
         *
         * @param clips clip names
         * @return this builder
         */
        public Builder firstPersonClips(Collection<String> clips) {
            if (clips != null) {
                for (String clip : clips) {
                    if (clip != null && !clip.isEmpty()) {
                        this.firstPersonClips.add(clip);
                    }
                }
            }
            return this;
        }

        /**
         * Adds an explicit binding for third-person view.
         *
         * @param id semantic action
         * @param clipName model clip name
         * @return this builder
         */
        public Builder explicitThirdPerson(ActionId id, String clipName) {
            return explicit(ActionPerspective.THIRD_PERSON, id, clipName);
        }

        /**
         * Adds an explicit binding for first-person view.
         *
         * @param id semantic action
         * @param clipName model clip name
         * @return this builder
         */
        public Builder explicitFirstPerson(ActionId id, String clipName) {
            return explicit(ActionPerspective.FIRST_PERSON, id, clipName);
        }

        /**
         * Adds an explicit binding for one perspective.
         *
         * @param perspective perspective
         * @param id semantic action
         * @param clipName model clip name
         * @return this builder
         */
        public Builder explicit(ActionPerspective perspective, ActionId id, String clipName) {
            if (perspective == null || id == null || clipName == null || clipName.isEmpty()) {
                throw new IllegalArgumentException("explicit binding requires non-null perspective, id and non-empty clipName");
            }
            if (perspective == ActionPerspective.FIRST_PERSON) {
                explicitFirstPerson.put(id, clipName);
            } else {
                explicitThirdPerson.put(id, clipName);
            }
            return this;
        }

        /**
         * Adds all explicit bindings from a map for one perspective.
         *
         * @param perspective perspective
         * @param map action-to-clip map
         * @return this builder
         */
        public Builder explicitAll(ActionPerspective perspective, Map<ActionId, String> map) {
            if (map != null) {
                for (Map.Entry<ActionId, String> entry : map.entrySet()) {
                    explicit(perspective, entry.getKey(), entry.getValue());
                }
            }
            return this;
        }

        /**
         * Registers ordered convention clip names for an action in one perspective.
         *
         * @param perspective perspective
         * @param id semantic action
         * @param candidates ordered candidate clip names
         * @return this builder
         */
        public Builder convention(ActionPerspective perspective, ActionId id, List<String> candidates) {
            if (perspective == null || id == null || candidates == null) {
                throw new IllegalArgumentException("convention requires non-null arguments");
            }
            if (candidates.isEmpty()) {
                return this;
            }
            java.util.ArrayList<String> clean = new java.util.ArrayList<>(candidates.size());
            for (String candidate : candidates) {
                if (candidate != null && !candidate.isEmpty()) {
                    clean.add(candidate);
                }
            }
            if (!clean.isEmpty()) {
                Map<ActionId, List<String>> target = perspective == ActionPerspective.FIRST_PERSON
                        ? conventionFirstPerson : conventionThirdPerson;
                target.put(id, clean);
            }
            return this;
        }

        /**
         * Appends a regex matching rule.
         *
         * @param rule the rule
         * @return this builder
         */
        public Builder regexRule(RegexRule rule) {
            if (rule == null) {
                throw new IllegalArgumentException("regexRule must not be null");
            }
            this.regexRules.add(rule);
            return this;
        }

        /**
         * Builds the immutable {@link ActionBindingTable}.
         *
         * @return the table
         */
        public ActionBindingTable build() {
            return new ActionBindingTable(this);
        }
    }
}
