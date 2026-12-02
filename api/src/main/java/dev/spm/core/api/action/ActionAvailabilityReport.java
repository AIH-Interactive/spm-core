package dev.spm.core.api.action;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Structured per-model availability diagnostic produced by {@link ActionResolver#inspect}.
 *
 * <p>Answers questions such as "why won't my model wave?" directly from structured resolution
 * data: every catalog action records its {@link ActionResolutionSource}, resolved clip name,
 * fallback trace, whether the format requires it, and a human-readable reason.
 */
public final class ActionAvailabilityReport {
    /**
     * Resolution diagnostic for one action on the inspected model.
     *
     * @param id semantic action
     * @param source tier that satisfied the action
     * @param clipName resolved clip name, or {@code null} for vanilla/unavailable
     * @param fallbackPath ordered trace of candidates attempted
     * @param reason human-readable explanation of how/why this result was reached
     * @param requiredForFormat whether the inspected format declares this action as required
     */
    public record Entry(
            ActionId id,
            ActionResolutionSource source,
            String clipName,
            List<String> fallbackPath,
            String reason,
            boolean requiredForFormat) {
        /** Validates fields and freezes {@code fallbackPath}. */
        public Entry {
            if (id == null || source == null || reason == null) {
                throw new IllegalArgumentException("report entry requires non-null id, source and reason");
            }
            fallbackPath = fallbackPath == null ? List.of() : List.copyOf(fallbackPath);
        }
    }

    private final String modelId;
    private final ActionFormatKind format;
    private final ActionPerspective perspective;
    private final List<Entry> entries;
    private final Map<ActionId, Entry> byId;

    /**
     * Creates a report from ordered entries.
     *
     * @param modelId identifier of the inspected model
     * @param format format family, may be {@code null}
     * @param perspective inspected perspective
     * @param entries ordered diagnostic entries
     */
    public ActionAvailabilityReport(
            String modelId,
            ActionFormatKind format,
            ActionPerspective perspective,
            List<Entry> entries) {
        if (modelId == null || modelId.isEmpty() || perspective == null || entries == null) {
            throw new IllegalArgumentException("report requires non-empty modelId, perspective and entries");
        }
        this.modelId = modelId;
        this.format = format;
        this.perspective = perspective;
        this.entries = List.copyOf(entries);
        Map<ActionId, Entry> map = new java.util.HashMap<>(entries.size());
        for (Entry entry : this.entries) {
            map.put(entry.id(), entry);
        }
        this.byId = Collections.unmodifiableMap(map);
    }

    /** @return inspected model identifier */
    public String modelId() {
        return modelId;
    }

    /** @return format family, or empty if format-unconstrained */
    public Optional<ActionFormatKind> format() {
        return Optional.ofNullable(format);
    }

    /** @return inspected perspective */
    public ActionPerspective perspective() {
        return perspective;
    }

    /** @return immutable list of entries in catalog ordinal order */
    public List<Entry> entries() {
        return entries;
    }

    /**
     * Looks up the diagnostic for one action.
     *
     * @param id semantic action
     * @return the entry, or empty if unknown
     */
    public Optional<Entry> entry(ActionId id) {
        return Optional.ofNullable(byId.get(id));
    }

    /**
     * Returns every entry that resolved at a specific tier.
     *
     * @param source resolution source
     * @return immutable list
     */
    public List<Entry> bySource(ActionResolutionSource source) {
        java.util.ArrayList<Entry> filtered = new java.util.ArrayList<>();
        for (Entry entry : entries) {
            if (entry.source() == source) {
                filtered.add(entry);
            }
        }
        return List.copyOf(filtered);
    }

    /**
     * Returns every required action for {@link #format()} that resolved as {@link ActionResolutionSource#UNAVAILABLE}.
     *
     * @return immutable list of missing required actions
     */
    public List<Entry> missingRequired() {
        java.util.ArrayList<Entry> missing = new java.util.ArrayList<>();
        for (Entry entry : entries) {
            if (entry.requiredForFormat() && entry.source() == ActionResolutionSource.UNAVAILABLE) {
                missing.add(entry);
            }
        }
        return List.copyOf(missing);
    }

    /**
     * Tests whether every action required for {@link #format()} is available.
     *
     * @return {@code true} if {@link #missingRequired()} is empty
     */
    public boolean allRequiredAvailable() {
        return missingRequired().isEmpty();
    }

    /**
     * Counts entries by {@link ActionResolutionSource}.
     *
     * @return immutable map covering every source constant
     */
    public Map<ActionResolutionSource, Integer> counts() {
        EnumMap<ActionResolutionSource, Integer> map = new EnumMap<>(ActionResolutionSource.class);
        for (ActionResolutionSource source : ActionResolutionSource.values()) {
            map.put(source, 0);
        }
        for (Entry entry : entries) {
            map.put(entry.source(), map.get(entry.source()) + 1);
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * Formats a concise summary header for logs and diagnostic screens.
     *
     * @return summary string
     */
    public String formatSummary() {
        Map<ActionResolutionSource, Integer> c = counts();
        return "ActionAvailabilityReport[model=" + modelId
                + ", format=" + (format == null ? "ANY" : format)
                + ", perspective=" + perspective
                + ", total=" + entries.size()
                + ", model=" + c.get(ActionResolutionSource.MODEL)
                + ", library=" + c.get(ActionResolutionSource.ENGINE_LIBRARY)
                + ", vanilla=" + c.get(ActionResolutionSource.VANILLA_HUMANOID)
                + ", unavailable=" + c.get(ActionResolutionSource.UNAVAILABLE)
                + ", missingRequired=" + missingRequired().size() + "]";
    }
}
