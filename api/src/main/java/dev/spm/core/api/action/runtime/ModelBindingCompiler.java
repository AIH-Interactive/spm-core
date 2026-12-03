package dev.spm.core.api.action.runtime;

import dev.spm.core.api.ModelSourceKind;
import dev.spm.core.api.action.ActionAvailabilityReport;
import dev.spm.core.api.action.ActionBindingTable;
import dev.spm.core.api.action.ActionCatalog;
import dev.spm.core.api.action.ActionFormatKind;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionPerspective;
import dev.spm.core.api.action.ActionResolver;
import dev.spm.core.api.action.EngineActionLibrary;
import dev.spm.core.api.action.FormatBinder;
import dev.spm.core.api.action.ModelClipInventory;

import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Assembly-time compiler that turns a model's clip inventory, its binder family and optional
 * explicit bindings into immutable action metadata ({@link ActionBindingTable},
 * {@link EngineActionLibrary} and {@link ActionAvailabilityReport}).
 *
 * <p>The Host owns the engine action library, because its clip payloads (keyframes, Molang) stay in
 * the Host. Pass it in through {@link #compile(CompileRequest)}'s override or through an
 * {@link EngineLibrarySource}. <strong>Host wiring must compile in strict mode</strong>
 * ({@link #compileStrict} / {@link CompileRequest#ofRequired}) so that a forgotten preset injection
 * fails loudly instead of silently emptying tier 2 of the {@link ActionResolver}; the non-strict
 * overloads keep the historical behaviour and log one warning per binder family.
 */
public final class ModelBindingCompiler {

    private static volatile System.Logger LOGGER = System.getLogger(ModelBindingCompiler.class.getName());
    private static final Set<ActionFormatKind> WARNED_EMPTY_LIBRARY = EnumSet.noneOf(ActionFormatKind.class);

    /**
     * Supplies the Host's engine action library for a binder family.
     *
     * <p>This is the injection point that replaced the Host's built-in preset lookup: the kernel
     * never loads Host resources, so the caller decides what (if anything) tier 2 offers.
     */
    @FunctionalInterface
    public interface EngineLibrarySource {

        /**
         * Returns the engine library to use for a binder family.
         *
         * @param format the binder family
         * @return the library; {@code null} is treated as empty unless this source is wrapped in
         *     {@link #required(EngineLibrarySource)}
         */
        EngineActionLibrary libraryFor(ActionFormatKind format);

        /**
         * Returns a source that never supplies an engine library (tier 2 deliberately disabled).
         *
         * <p>Use this only when the caller really wants tier 2 off; a Host wiring mistake is better
         * expressed by {@link #required(EngineLibrarySource)} or
         * {@link CompileRequest#requireEngineLibrary()}.
         *
         * @return the empty source
         */
        static EngineLibrarySource none() {
            return format -> EngineActionLibrary.empty();
        }

        /**
         * Wraps a source so that it must actually produce a library: a {@code null} result fails
         * loudly at compile time instead of silently emptying tier 2.
         *
         * <p>Host call sites should read
         * {@code EngineLibrarySource.required(BuiltinDefaultActionPreset::engineActionLibrary)} —
         * "this Host must have a built-in preset library".
         *
         * @param delegate the real provider
         * @return a source that rejects a {@code null} library
         */
        static EngineLibrarySource required(EngineLibrarySource delegate) {
            Objects.requireNonNull(delegate, "delegate");
            return format -> {
                EngineActionLibrary library = delegate.libraryFor(format);
                if (library == null) {
                    throw new IllegalStateException(
                            "engine library source declared required returned null for " + format
                                    + "; the Host must supply a library for this format");
                }
                return library;
            };
        }
    }

    /**
     * One compile request.
     *
     * @param modelId the model identifier, {@code "unknown"} when absent
     * @param format the binder family
     * @param thirdPersonClips the model's third-person clip names
     * @param firstPersonClips the model's first-person clip names
     * @param explicitThirdPerson explicit third-person bindings declared by the model
     * @param explicitFirstPerson explicit first-person bindings declared by the model
     * @param engineLibraryOverride the Host engine library, {@code null} to use {@code engineLibrarySource}
     * @param engineLibrarySource the Host engine library provider, {@code null} for none
     * @param requireEngineLibrary whether an empty resolved engine library is an error instead of a warning
     */
    public record CompileRequest(
            String modelId,
            ActionFormatKind format,
            Collection<String> thirdPersonClips,
            Collection<String> firstPersonClips,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson,
            EngineActionLibrary engineLibraryOverride,
            EngineLibrarySource engineLibrarySource,
            boolean requireEngineLibrary) {

        public CompileRequest {
            format = normalizeFormat(format);
            explicitThirdPerson = explicitThirdPerson == null ? Map.of() : explicitThirdPerson;
            explicitFirstPerson = explicitFirstPerson == null ? Map.of() : explicitFirstPerson;
            engineLibrarySource = engineLibrarySource == null ? EngineLibrarySource.none() : engineLibrarySource;
        }

        /**
         * Creates a non-strict request (the historical 8-argument shape).
         *
         * @param modelId the model identifier, {@code null} means {@code "unknown"}
         * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
         * @param thirdPersonClips the model's third-person clip names
         * @param firstPersonClips the model's first-person clip names
         * @param explicitThirdPerson explicit third-person bindings
         * @param explicitFirstPerson explicit first-person bindings
         * @param engineLibraryOverride the Host engine library, {@code null} to use the source
         * @param engineLibrarySource the engine library provider, {@code null} for none
         */
        public CompileRequest(
                String modelId,
                ActionFormatKind format,
                Collection<String> thirdPersonClips,
                Collection<String> firstPersonClips,
                Map<ActionId, String> explicitThirdPerson,
                Map<ActionId, String> explicitFirstPerson,
                EngineActionLibrary engineLibraryOverride,
                EngineLibrarySource engineLibrarySource) {
            this(modelId, format, thirdPersonClips, firstPersonClips, explicitThirdPerson, explicitFirstPerson,
                    engineLibraryOverride, engineLibrarySource, false);
        }

        /**
         * Creates a request without an engine library override.
         *
         * @param modelId the model identifier
         * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
         * @param thirdPersonClips the model's third-person clip names
         * @param firstPersonClips the model's first-person clip names
         * @param explicitThirdPerson explicit third-person bindings
         * @param explicitFirstPerson explicit first-person bindings
         * @param engineLibrarySource the engine library provider, {@code null} for none
         * @return the request
         */
        public static CompileRequest of(
                String modelId,
                ActionFormatKind format,
                Collection<String> thirdPersonClips,
                Collection<String> firstPersonClips,
                Map<ActionId, String> explicitThirdPerson,
                Map<ActionId, String> explicitFirstPerson,
                EngineLibrarySource engineLibrarySource) {
            return new CompileRequest(modelId, format, thirdPersonClips, firstPersonClips,
                    explicitThirdPerson, explicitFirstPerson, null, engineLibrarySource);
        }

        /**
         * Creates a strict request without an engine library override: an empty resolved library
         * fails compilation instead of degrading tier 2.
         *
         * @param modelId the model identifier
         * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
         * @param thirdPersonClips the model's third-person clip names
         * @param firstPersonClips the model's first-person clip names
         * @param explicitThirdPerson explicit third-person bindings
         * @param explicitFirstPerson explicit first-person bindings
         * @param engineLibrarySource the engine library provider
         * @return the strict request
         */
        public static CompileRequest ofRequired(
                String modelId,
                ActionFormatKind format,
                Collection<String> thirdPersonClips,
                Collection<String> firstPersonClips,
                Map<ActionId, String> explicitThirdPerson,
                Map<ActionId, String> explicitFirstPerson,
                EngineLibrarySource engineLibrarySource) {
            return new CompileRequest(modelId, format, thirdPersonClips, firstPersonClips,
                    explicitThirdPerson, explicitFirstPerson, null, engineLibrarySource, true);
        }

        /**
         * Returns a copy of this request with the strict flag replaced.
         *
         * @param require whether an empty engine library is an error
         * @return the adjusted request
         */
        public CompileRequest withRequiredEngineLibrary(boolean require) {
            return new CompileRequest(modelId, format, thirdPersonClips, firstPersonClips,
                    explicitThirdPerson, explicitFirstPerson, engineLibraryOverride, engineLibrarySource, require);
        }
    }

    /**
     * The compiled action metadata of one model.
     *
     * @param catalog the catalog used
     * @param format the binder family used
     * @param bindingTable the compiled binding table
     * @param engineLibrary the engine library used
     * @param resolver the resolver built on both
     * @param thirdPersonReport the third-person availability report
     * @param firstPersonReport the first-person availability report
     */
    public record CompiledModelActions(
            ActionCatalog catalog,
            ActionFormatKind format,
            ActionBindingTable bindingTable,
            EngineActionLibrary engineLibrary,
            ActionResolver resolver,
            ActionAvailabilityReport thirdPersonReport,
            ActionAvailabilityReport firstPersonReport) {
    }

    private ModelBindingCompiler() {
    }

    /**
     * Compiles a model's actions with no explicit bindings and no Host engine library.
     *
     * @param modelId the model identifier, may be {@code null}
     * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
     * @param thirdPersonClips the model's third-person clip names, may be {@code null}
     * @param firstPersonClips the model's first-person clip names, may be {@code null}
     * @return the compiled metadata
     */
    public static CompiledModelActions compile(
            String modelId,
            ActionFormatKind format,
            Collection<String> thirdPersonClips,
            Collection<String> firstPersonClips) {
        return compile(modelId, format, thirdPersonClips, firstPersonClips, Map.of(), Map.of(), null);
    }

    /**
     * Compiles a model's actions with explicit bindings and no Host engine library.
     *
     * @param modelId the model identifier, may be {@code null}
     * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
     * @param thirdPersonClips the model's third-person clip names, may be {@code null}
     * @param firstPersonClips the model's first-person clip names, may be {@code null}
     * @param explicitThirdPerson explicit third-person bindings, may be {@code null}
     * @param explicitFirstPerson explicit first-person bindings, may be {@code null}
     * @return the compiled metadata
     */
    public static CompiledModelActions compile(
            String modelId,
            ActionFormatKind format,
            Collection<String> thirdPersonClips,
            Collection<String> firstPersonClips,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson) {
        return compile(modelId, format, thirdPersonClips, firstPersonClips,
                explicitThirdPerson, explicitFirstPerson, null);
    }

    /**
     * Compiles a model's actions, optionally reusing a Host-supplied engine library.
     *
     * @param modelId the model identifier, may be {@code null}
     * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
     * @param thirdPersonClips the model's third-person clip names, may be {@code null}
     * @param firstPersonClips the model's first-person clip names, may be {@code null}
     * @param explicitThirdPerson explicit third-person bindings, may be {@code null}
     * @param explicitFirstPerson explicit first-person bindings, may be {@code null}
     * @param engineLibraryOverride the Host engine library, {@code null} disables tier 2
     * @return the compiled metadata
     */
    public static CompiledModelActions compile(
            String modelId,
            ActionFormatKind format,
            Collection<String> thirdPersonClips,
            Collection<String> firstPersonClips,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson,
            EngineActionLibrary engineLibraryOverride) {
        return compileInternal(new CompileRequest(
                modelId, format, thirdPersonClips, firstPersonClips,
                explicitThirdPerson, explicitFirstPerson, engineLibraryOverride, null));
    }

    /**
     * Compiles a model's actions, asking a provider for the Host engine library.
     *
     * @param modelId the model identifier, may be {@code null}
     * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
     * @param thirdPersonClips the model's third-person clip names, may be {@code null}
     * @param firstPersonClips the model's first-person clip names, may be {@code null}
     * @param explicitThirdPerson explicit third-person bindings, may be {@code null}
     * @param explicitFirstPerson explicit first-person bindings, may be {@code null}
     * @param source the engine library provider, {@code null} disables tier 2
     * @return the compiled metadata
     */
    public static CompiledModelActions compileWithLibrarySource(
            String modelId,
            ActionFormatKind format,
            Collection<String> thirdPersonClips,
            Collection<String> firstPersonClips,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson,
            EngineLibrarySource source) {
        return compileInternal(new CompileRequest(
                modelId, format, thirdPersonClips, firstPersonClips,
                explicitThirdPerson, explicitFirstPerson, null, source));
    }

    /**
     * Compiles a model's actions in strict mode: the resolved engine library must be non-empty.
     *
     * <p>Host wiring must use this overload (or
     * {@link CompileRequest#ofRequired}). A forgotten preset injection is a wiring bug, not a
     * degradation: it silently empties tier 2 and every action falls through to the model or the
     * procedural humanoid, which is exactly the class of silent fallback this engine exists to
     * remove.
     *
     * @param modelId the model identifier, may be {@code null}
     * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
     * @param thirdPersonClips the model's third-person clip names, may be {@code null}
     * @param firstPersonClips the model's first-person clip names, may be {@code null}
     * @param explicitThirdPerson explicit third-person bindings, may be {@code null}
     * @param explicitFirstPerson explicit first-person bindings, may be {@code null}
     * @param source the engine library provider
     * @return the compiled metadata
     * @throws IllegalArgumentException when the resolved engine library is empty
     */
    public static CompiledModelActions compileStrict(
            String modelId,
            ActionFormatKind format,
            Collection<String> thirdPersonClips,
            Collection<String> firstPersonClips,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson,
            EngineLibrarySource source) {
        return compileInternal(new CompileRequest(
                modelId, format, thirdPersonClips, firstPersonClips,
                explicitThirdPerson, explicitFirstPerson, null, source, true));
    }

    /**
     * Compiles a model's actions in strict mode with a fixed engine library.
     *
     * @param modelId the model identifier, may be {@code null}
     * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
     * @param thirdPersonClips the model's third-person clip names, may be {@code null}
     * @param firstPersonClips the model's first-person clip names, may be {@code null}
     * @param explicitThirdPerson explicit third-person bindings, may be {@code null}
     * @param explicitFirstPerson explicit first-person bindings, may be {@code null}
     * @param engineLibraryOverride the Host engine library, must be non-empty
     * @return the compiled metadata
     * @throws IllegalArgumentException when the engine library is empty
     */
    public static CompiledModelActions compileStrict(
            String modelId,
            ActionFormatKind format,
            Collection<String> thirdPersonClips,
            Collection<String> firstPersonClips,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson,
            EngineActionLibrary engineLibraryOverride) {
        return compileInternal(new CompileRequest(
                modelId, format, thirdPersonClips, firstPersonClips,
                explicitThirdPerson, explicitFirstPerson, engineLibraryOverride, null, true));
    }

    /**
     * Compiles a model's actions from a fully described request.
     *
     * @param request the request
     * @return the compiled metadata
     * @throws IllegalArgumentException when the request requires an engine library and none resolves
     */
    public static CompiledModelActions compile(CompileRequest request) {
        Objects.requireNonNull(request, "request");
        return compileInternal(request);
    }

    private static CompiledModelActions compileInternal(CompileRequest request) {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        ActionFormatKind format = normalizeFormat(request.format());
        String safeModelId = (request.modelId() == null || request.modelId().isEmpty()) ? "unknown" : request.modelId();
        ModelClipInventory inventory = ModelClipInventory.of(request.thirdPersonClips(), request.firstPersonClips());
        Map<ActionId, String> effectiveExplicitTp = buildEffectiveExplicitThirdPerson(
                format, inventory.thirdPersonClips(), request.explicitThirdPerson());
        FormatBinder binder = FormatBinder.forFormat(format);
        ActionBindingTable bindingTable = binder.bind(
                catalog,
                inventory,
                effectiveExplicitTp,
                request.explicitFirstPerson());
        EngineActionLibrary engineLibrary = request.engineLibraryOverride() != null
                ? request.engineLibraryOverride()
                : defaultEngineLibraryFor(format, request.engineLibrarySource());
        checkEngineLibrary(engineLibrary, format, safeModelId, request.requireEngineLibrary());
        ActionResolver resolver = new ActionResolver(catalog, engineLibrary);
        ActionAvailabilityReport thirdPersonReport = resolver.inspect(
                safeModelId, format, bindingTable, ActionPerspective.THIRD_PERSON);
        ActionAvailabilityReport firstPersonReport = resolver.inspect(
                safeModelId, format, bindingTable, ActionPerspective.FIRST_PERSON);
        return new CompiledModelActions(
                catalog,
                format,
                bindingTable,
                engineLibrary,
                resolver,
                thirdPersonReport,
                firstPersonReport);
    }

    /**
     * Fails or warns when the resolved engine library is empty.
     *
     * <p>Strict mode throws, so a Host wiring mistake cannot ship. Non-strict mode keeps the
     * historical behaviour for callers that legitimately run without tier 2, but records one
     * warning per binder family: every family the Host ships a preset for
     * ({@code BuiltinDefaultActionPreset} for YSM, {@code BuiltinBbmodelActionPreset} for bbmodel and
     * Figura) should have produced a library, so an empty one is a wiring smell rather than a
     * design choice. One line per JVM per family, never per frame.
     *
     * @param library the resolved library
     * @param format the binder family
     * @param modelId the model identifier used in diagnostics
     * @param required whether an empty library is an error
     * @throws IllegalArgumentException when {@code required} and the library is empty
     */
    private static void checkEngineLibrary(
            EngineActionLibrary library, ActionFormatKind format, String modelId, boolean required) {
        if (!library.clips(ActionPerspective.THIRD_PERSON).isEmpty()
                || !library.clips(ActionPerspective.FIRST_PERSON).isEmpty()) {
            return;
        }
        if (required) {
            throw new IllegalArgumentException(
                    "model '" + modelId + "' (" + format + ") requires an engine action library, but the resolved"
                            + " library is empty: the Host must inject its built-in action preset library"
                            + " (EngineActionLibrary, EngineLibrarySource or EngineLibrarySource.required(...))"
                            + " instead of leaving tier 2 disabled");
        }
        if (expectsEnginePreset(format)) {
            warnEmptyEngineLibrary(format, modelId);
        }
    }

    /**
     * Declares whether a binder family is expected to have a Host-supplied engine preset library.
     *
     * <p>Today all three families do (YSM ships {@code BuiltinDefaultActionPreset}, bbmodel and
     * Figura share {@code BuiltinBbmodelActionPreset}); the method exists so a future family without
     * a preset can opt out of the warning instead of training users to ignore it.
     */
    private static boolean expectsEnginePreset(ActionFormatKind format) {
        return format != null;
    }

    private static void warnEmptyEngineLibrary(ActionFormatKind format, String modelId) {
        synchronized (WARNED_EMPTY_LIBRARY) {
            if (!WARNED_EMPTY_LIBRARY.add(format)) {
                return;
            }
        }
        String message = "[SPM-ACTION] engine action library is empty for format " + format
                + " (first seen on model '" + modelId + "'): tier 2 of ActionResolver is disabled, so"
                + " actions without a model clip fall back to the procedural humanoid. The Host should"
                + " inject its built-in preset library; use compileStrict/CompileRequest#ofRequired to"
                + " turn this into a hard failure.";
        LOGGER.log(System.Logger.Level.WARNING, message);
    }

    /**
     * Replaces the diagnostic logger. Package-private: only the runtime test suite needs it.
     *
     * @param replacement the logger to use, {@code null} restores the default
     */
    static void setLoggerForTesting(System.Logger replacement) {
        LOGGER = replacement == null ? System.getLogger(ModelBindingCompiler.class.getName()) : replacement;
    }

    /** Forgets which formats already warned, so a test can observe the first warning again. */
    static void resetEmptyEngineLibraryWarnings() {
        synchronized (WARNED_EMPTY_LIBRARY) {
            WARNED_EMPTY_LIBRARY.clear();
        }
    }


    /**
     * Normalizes a nullable binder family to the default {@link ActionFormatKind#YSM}.
     *
     * @param format the family, may be {@code null}
     * @return the non-null family
     */
    public static ActionFormatKind normalizeFormat(ActionFormatKind format) {
        return format == null ? ActionFormatKind.YSM : format;
    }

    /**
     * Maps a kernel import source kind onto its binder family.
     *
     * <p>Mirrors the Host's former {@code ModelSourceFormat} switch one-to-one: a native YSM model,
     * a built-in sample and an unknown format all compile as {@link ActionFormatKind#YSM}, bbmodel
     * as {@link ActionFormatKind#BBMODEL} and Figura as {@link ActionFormatKind#FIGURA}. Formats
     * without an action binder (glTF, V3D) and {@code null} also fall back to
     * {@link ActionFormatKind#YSM}, which is exactly what "unknown" meant before the migration.
     *
     * @param kind the import source kind, may be {@code null}
     * @return the binder family, never {@code null}
     */
    public static ActionFormatKind toActionFormatKind(ModelSourceKind kind) {
        return ActionFormatKind.of(kind).orElse(ActionFormatKind.YSM);
    }

    /**
     * Returns the engine library for a binder family.
     *
     * @param format the binder family, {@code null} means {@link ActionFormatKind#YSM}
     * @param source the Host provider, {@code null} means no engine library
     * @return the engine library, never {@code null}
     */
    public static EngineActionLibrary defaultEngineLibraryFor(ActionFormatKind format, EngineLibrarySource source) {
        ActionFormatKind safeFormat = normalizeFormat(format);
        if (source == null) {
            return EngineActionLibrary.empty();
        }
        EngineActionLibrary library = source.libraryFor(safeFormat);
        return library == null ? EngineActionLibrary.empty() : library;
    }

    /**
     * Supplements YSM model inventories with the standard YSM legacy clip conventions (mace
     * {@code hold_mainhand$minecraft:mace}, trident-as-spear {@code :spear}, shield blocking
     * {@code use_mainhand:shield}) so Tier-1 {@code MODEL} resolution binds directly instead of
     * falling through to {@code generic} regex matches. Caller-supplied explicit bindings always take
     * precedence.
     */
    private static Map<ActionId, String> buildEffectiveExplicitThirdPerson(
            ActionFormatKind format,
            Set<String> thirdPersonClips,
            Map<ActionId, String> callerExplicit) {
        if (format != ActionFormatKind.YSM || thirdPersonClips.isEmpty()) {
            return callerExplicit == null ? Map.of() : callerExplicit;
        }
        LinkedHashMap<ActionId, String> merged = new LinkedHashMap<>();
        if (!thirdPersonClips.contains("hold_mainhand:mace") && thirdPersonClips.contains("hold_mainhand$minecraft:mace")) {
            merged.put(ActionId.of("action.item_hold:mace"), "hold_mainhand$minecraft:mace");
        }
        if (!thirdPersonClips.contains("swing:mace") && thirdPersonClips.contains("swing$minecraft:mace")) {
            merged.put(ActionId.of("action.item_swing:mace"), "swing$minecraft:mace");
        }
        if (!thirdPersonClips.contains("hold_mainhand:trident") && thirdPersonClips.contains("hold_mainhand:spear")) {
            merged.put(ActionId.of("action.item_hold:trident"), "hold_mainhand:spear");
        }
        if (!thirdPersonClips.contains("use_mainhand:trident") && thirdPersonClips.contains("use_mainhand:spear")) {
            merged.put(ActionId.of("action.item_use:trident"), "use_mainhand:spear");
        }
        if (!thirdPersonClips.contains("swing:trident") && thirdPersonClips.contains("swing:spear")) {
            merged.put(ActionId.of("action.item_swing:trident"), "swing:spear");
        }
        if (!thirdPersonClips.contains("use_mainhand:block") && thirdPersonClips.contains("use_mainhand:shield")) {
            merged.put(ActionId.of("action.item_use:block"), "use_mainhand:shield");
        }
        if (callerExplicit != null && !callerExplicit.isEmpty()) {
            merged.putAll(callerExplicit);
        }
        return merged;
    }
}
