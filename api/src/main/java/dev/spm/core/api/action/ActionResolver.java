package dev.spm.core.api.action;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Three-tier action clip resolver:
 * <ol>
 *   <li>{@link ActionResolutionSource#MODEL}: model's own {@link ActionBindingTable} (direct ID,
 *       then its catalog {@code fallbackChain}).</li>
 *   <li>{@link ActionResolutionSource#ENGINE_LIBRARY}: Host-supplied {@link EngineActionLibrary}
 *       (direct ID, then its catalog {@code fallbackChain}).</li>
 *   <li>{@link ActionResolutionSource#VANILLA_HUMANOID}: procedural humanoid fallback when
 *       permitted by the action's {@link FallbackGroup}.</li>
 * </ol>
 *
 * <p>If no tier succeeds (or the action is unsupported for the model's format / requested
 * perspective), resolution yields {@link ActionResolutionSource#UNAVAILABLE}.
 *
 * <p>Resolution never returns clip payloads or branches on format-specific clip semantics; all
 * format differences are encapsulated in {@link FormatBinder} and catalog capability flags.
 */
public final class ActionResolver {
    private final ActionCatalog catalog;
    private final EngineActionLibrary library;

    /**
     * Creates a resolver backed by a catalog and an engine library.
     *
     * @param catalog the action catalog
     * @param library the engine action library (use {@link EngineActionLibrary#empty()} if none)
     */
    public ActionResolver(ActionCatalog catalog, EngineActionLibrary library) {
        if (catalog == null || library == null) {
            throw new IllegalArgumentException("catalog and library must not be null");
        }
        this.catalog = catalog;
        this.library = library;
    }

    /**
     * Creates a resolver with an empty engine library.
     *
     * @param catalog the action catalog
     */
    public ActionResolver(ActionCatalog catalog) {
        this(catalog, EngineActionLibrary.empty());
    }

    /**
     * Resolves an action without format filtering.
     *
     * @param id semantic action
     * @param bindings model-side binding table
     * @param perspective camera perspective
     * @return the resolved clip name and fallback trace
     */
    public ResolvedClipName resolve(ActionId id, ActionBindingTable bindings, ActionPerspective perspective) {
        return resolveDetailed(id, null, bindings, perspective).resolved();
    }

    /**
     * Resolves an action with format capability checks.
     *
     * @param id semantic action
     * @param format model format family (may be {@code null} to skip format capability filtering)
     * @param bindings model-side binding table
     * @param perspective camera perspective
     * @return the resolved clip name and fallback trace
     */
    public ResolvedClipName resolve(
            ActionId id,
            ActionFormatKind format,
            ActionBindingTable bindings,
            ActionPerspective perspective) {
        return resolveDetailed(id, format, bindings, perspective).resolved();
    }

    /**
     * Convenience helper for third-person resolution.
     *
     * @param id semantic action
     * @param format model format family (may be {@code null})
     * @param bindings model-side binding table
     * @return the resolved clip name and fallback trace
     */
    public ResolvedClipName resolveThirdPerson(ActionId id, ActionFormatKind format, ActionBindingTable bindings) {
        return resolve(id, format, bindings, ActionPerspective.THIRD_PERSON);
    }

    /**
     * Convenience helper for first-person resolution.
     *
     * @param id semantic action
     * @param format model format family (may be {@code null})
     * @param bindings model-side binding table
     * @return the resolved clip name and fallback trace
     */
    public ResolvedClipName resolveFirstPerson(ActionId id, ActionFormatKind format, ActionBindingTable bindings) {
        return resolve(id, format, bindings, ActionPerspective.FIRST_PERSON);
    }

    /**
     * Inspects every action in the catalog and produces a structured diagnostic report.
     *
     * @param modelId identifier of the inspected model
     * @param format model format family (may be {@code null})
     * @param bindings model-side binding table
     * @param perspective camera perspective
     * @return the structured availability report
     */
    public ActionAvailabilityReport inspect(
            String modelId,
            ActionFormatKind format,
            ActionBindingTable bindings,
            ActionPerspective perspective) {
        if (modelId == null || modelId.isEmpty() || perspective == null) {
            throw new IllegalArgumentException("inspect requires non-empty modelId and perspective");
        }
        ActionBindingTable table = bindings == null ? ActionBindingTable.empty() : bindings;
        List<ActionDescriptor> descriptors = catalog.descriptors();
        List<ActionAvailabilityReport.Entry> entries = new ArrayList<>(descriptors.size());
        for (ActionDescriptor descriptor : descriptors) {
            ResolutionOutcome outcome = resolveDetailed(descriptor.id(), format, table, perspective);
            boolean required = format != null && descriptor.requiredFor(format);
            ResolvedClipName resolved = outcome.resolved();
            entries.add(new ActionAvailabilityReport.Entry(
                    descriptor.id(),
                    resolved.source(),
                    resolved.clipName(),
                    resolved.fallbackPath(),
                    outcome.reason(),
                    required));
        }
        return new ActionAvailabilityReport(modelId, format, perspective, entries);
    }

    private record ResolutionOutcome(ResolvedClipName resolved, String reason) {
    }

    private ResolutionOutcome resolveDetailed(
            ActionId id,
            ActionFormatKind format,
            ActionBindingTable bindings,
            ActionPerspective perspective) {
        if (id == null || perspective == null) {
            throw new IllegalArgumentException("id and perspective must not be null");
        }
        ActionBindingTable table = bindings == null ? ActionBindingTable.empty() : bindings;
        Optional<ActionDescriptor> descriptorOpt = catalog.find(id);
        if (descriptorOpt.isEmpty()) {
            List<String> path = List.of("unavailable:" + id.key());
            return new ResolutionOutcome(
                    new ResolvedClipName(null, ActionResolutionSource.UNAVAILABLE, path),
                    "unknown action " + id.key());
        }
        ActionDescriptor descriptor = descriptorOpt.get();
        if (format != null && !descriptor.supports(format)) {
            List<String> path = List.of("unsupported:" + format + ":" + id.key());
            return new ResolutionOutcome(
                    new ResolvedClipName(null, ActionResolutionSource.UNAVAILABLE, path),
                    "not supported for format " + format);
        }
        if (perspective == ActionPerspective.THIRD_PERSON && descriptor.firstPersonOnly()) {
            List<String> path = List.of("perspective-mismatch:" + id.key());
            return new ResolutionOutcome(
                    new ResolvedClipName(null, ActionResolutionSource.UNAVAILABLE, path),
                    "first-person only action requested in third-person");
        }

        List<String> path = new ArrayList<>();
        List<ActionId> candidates = candidates(id, format, perspective);
        String missingExplicitNote = table.missingExplicitNote(id, perspective).orElse(null);

        // Tier 1: MODEL
        for (int i = 0; i < candidates.size(); i++) {
            ActionId candidate = candidates.get(i);
            path.add("model:" + candidate.key());
            Optional<ActionBindingTable.BindingMatch> match = table.match(candidate, perspective);
            if (match.isPresent()) {
                ActionBindingTable.BindingMatch hit = match.get();
                String reason = i == 0
                        ? "resolved from model (" + hit.detail() + ")"
                        : "resolved from model via fallback " + candidate.key() + " (" + hit.detail() + ")";
                return new ResolutionOutcome(
                        new ResolvedClipName(hit.clipName(), ActionResolutionSource.MODEL, path),
                        reason);
            }
        }

        // Tier 2: ENGINE_LIBRARY
        for (int i = 0; i < candidates.size(); i++) {
            ActionId candidate = candidates.get(i);
            path.add("library:" + candidate.key());
            Optional<String> clip = library.clipName(candidate, perspective);
            if (clip.isPresent()) {
                String base = i == 0
                        ? "resolved from engine library (" + clip.get() + ")"
                        : "resolved from engine library via fallback " + candidate.key() + " (" + clip.get() + ")";
                String reason = missingExplicitNote == null ? base : missingExplicitNote + "; " + base;
                return new ResolutionOutcome(
                        new ResolvedClipName(clip.get(), ActionResolutionSource.ENGINE_LIBRARY, path),
                        reason);
            }
        }

        // Tier 3: VANILLA_HUMANOID
        if (catalog.vanillaFallback(id)) {
            path.add("vanilla:" + id.key());
            String base = "no model or engine library clip; falling back to procedural vanilla humanoid";
            String reason = missingExplicitNote == null ? base : missingExplicitNote + "; " + base;
            return new ResolutionOutcome(
                    new ResolvedClipName(null, ActionResolutionSource.VANILLA_HUMANOID, path),
                    reason);
        }

        path.add("unavailable:" + id.key());
        String base = "no model binding, no engine library clip, and vanilla fallback disabled";
        String reason = missingExplicitNote == null ? base : missingExplicitNote + "; " + base;
        return new ResolutionOutcome(
                new ResolvedClipName(null, ActionResolutionSource.UNAVAILABLE, path),
                reason);
    }

    private List<ActionId> candidates(ActionId primary, ActionFormatKind format, ActionPerspective perspective) {
        List<ActionId> chain = catalog.fallbackChain(primary);
        if (chain.isEmpty()) {
            return List.of(primary);
        }
        List<ActionId> result = new ArrayList<>(1 + chain.size());
        result.add(primary);
        for (ActionId fallback : chain) {
            ActionDescriptor desc = catalog.require(fallback);
            if (format != null && !desc.supports(format)) {
                continue;
            }
            if (perspective == ActionPerspective.THIRD_PERSON && desc.firstPersonOnly()) {
                continue;
            }
            result.add(fallback);
        }
        return result;
    }
}
