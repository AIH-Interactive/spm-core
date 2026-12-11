package dev.spm.core.scene;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable model-level compiled program inventory shared across all entity instances of the same
 * model.
 *
 * <p>Aggregates the compiled {@link PoseAnimationLibrary}, compiled JSON
 * {@link PoseControllerDefinition} templates, {@link CodedControllerDefinition} templates,
 * {@code fn.*} functions, {@link MolangHooks}, precompiled {@link MolangBytecode} instruction
 * streams (including fused timeline batches), a pre-allocated {@link VarStore} slot layout
 * template, and pre-scanned literal {@link MolangBindings.Call} metadata. Sharing one inventory
 * per model eliminates redundant per-entity compilation, script re-scanning, and first-frame
 * {@code SlotBinding} cache churn.</p>
 */
public final class ModelProgramInventory {
    private final String fingerprint;
    private final PoseAnimationLibrary library;
    private final Map<String, PoseControllerDefinition> controllers;
    private final List<CodedControllerDefinition> codedControllers;
    private final Map<String, MolangProgram> functions;
    private final MolangHooks hooks;
    private final ParallelSafetyReport parallelSafety;
    private final Set<String> variableNames;
    private final Set<MolangBindings.Call> literalHostCalls;
    final VarStore varLayoutTemplate;

    private ModelProgramInventory(
            String fingerprint,
            PoseAnimationLibrary library,
            Map<String, PoseControllerDefinition> controllers,
            List<CodedControllerDefinition> codedControllers,
            Map<String, MolangProgram> functions,
            MolangHooks hooks,
            ParallelSafetyReport parallelSafety,
            VarStore varLayoutTemplate) {
        this.fingerprint = fingerprint;
        this.library = library;
        this.controllers = controllers;
        this.codedControllers = codedControllers;
        this.functions = functions;
        this.hooks = hooks;
        this.parallelSafety = parallelSafety;
        this.variableNames = parallelSafety.referencedVariables();
        this.literalHostCalls = parallelSafety.literalHostCalls();
        this.varLayoutTemplate = varLayoutTemplate;
    }

    /** Compiles and pre-binds a model-level program inventory from already decoded scene assets. */
    public static ModelProgramInventory compile(
            String fingerprint,
            PoseAnimationLibrary library,
            Map<String, PoseControllerDefinition> controllers,
            List<CodedControllerDefinition> codedControllers,
            Map<String, MolangProgram> functions,
            MolangHooks hooks) {
        Objects.requireNonNull(fingerprint, "fingerprint");
        if (fingerprint.isBlank()) throw new IllegalArgumentException("fingerprint must not be blank");
        Objects.requireNonNull(library, "library");
        Map<String, PoseControllerDefinition> safeControllers = controllers == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(controllers));
        List<CodedControllerDefinition> safeCoded = codedControllers == null
                ? List.of()
                : List.copyOf(codedControllers);
        Map<String, MolangProgram> safeFunctions = MolangContext.functionCopy(functions == null ? Map.of() : functions);
        MolangHooks safeHooks = hooks == null ? MolangHooks.empty() : hooks;

        for (var entry : safeControllers.entrySet()) {
            if (entry.getValue().library != library) {
                throw new IllegalArgumentException("Controller '" + entry.getKey() + "' belongs to a different library");
            }
        }
        for (var def : safeCoded) {
            if (def.jsonController() != null && def.jsonController().library != library) {
                throw new IllegalArgumentException("Coded controller '" + def.name() + "' belongs to a different library");
            }
        }

        // 1. Collect all programs and static metadata (variables, queries, functions, literal/dynamic host calls).
        MolangProgram.ProgramMetadataCollector collector = new MolangProgram.ProgramMetadataCollector();
        List<MolangProgram> numPrograms = new ArrayList<>();
        List<MolangProgram> valPrograms = new ArrayList<>();
        List<MolangProgram> voidPrograms = new ArrayList<>();
        List<PoseAnimationLibrary.Event> multiInstructionEvents = new ArrayList<>();

        // Pre-warm clip summaries so entity init never re-walks clip bone tracks.
        library.summaries();

        for (PoseAnimationLibrary.Clip clip : library.allClips()) {
            collectScalar(clip.blendWeight(), "", collector, numPrograms);
            collectScalar(clip.startDelay(), "", collector, numPrograms);
            collectScalar(clip.loopDelay(), "", collector, numPrograms);
            collectScalar(clip.animTimeUpdate(), "", collector, numPrograms);
            for (PoseAnimationLibrary.BoneTracks bone : clip.bones()) {
                collectTrack(bone.rotation(), collector, numPrograms);
                collectTrack(bone.position(), collector, numPrograms);
                collectTrack(bone.scale(), collector, numPrograms);
            }
            for (PoseAnimationLibrary.Event event : clip.events()) {
                List<MolangProgram> instrs = event.instructions();
                for (MolangProgram instr : instrs) {
                    collector.collect(instr, "");
                    if (instrs.size() == 1) {
                        voidPrograms.add(instr);
                    }
                }
                if (instrs.size() > 1) {
                    multiInstructionEvents.add(event);
                }
            }
        }

        Set<PoseControllerDefinition> visitedJsonControllers = new LinkedHashSet<>();
        for (var entry : safeControllers.entrySet()) {
            visitedJsonControllers.add(entry.getValue());
            collectPoseController(entry.getKey(), entry.getValue(), collector, numPrograms, voidPrograms);
        }
        for (CodedControllerDefinition def : safeCoded) {
            String scope = def.name();
            if (def.predicate() != null) {
                collector.collect(def.predicate(), scope);
                numPrograms.add(def.predicate());
            }
            if (def.fallback() != null) {
                for (CodedFallbackPlan.Branch branch : def.fallback().branches()) {
                    if (branch.condition() != null) {
                        collector.collect(branch.condition(), scope);
                        numPrograms.add(branch.condition());
                    }
                }
            }
            if (def.jsonController() != null && visitedJsonControllers.add(def.jsonController())) {
                collectPoseController(scope, def.jsonController(), collector, numPrograms, voidPrograms);
            }
        }
        for (MolangProgram fn : safeFunctions.values()) {
            collector.collect(fn, "");
            valPrograms.add(fn);
        }
        collectHookList(safeHooks.initialize(), collector, voidPrograms);
        collectHookList(safeHooks.beforeStep(), collector, voidPrograms);
        collectHookList(safeHooks.afterStep(), collector, voidPrograms);
        collectHookList(safeHooks.afterFrame(), collector, voidPrograms);
        collectHookList(safeHooks.defer(), collector, voidPrograms);
        collectHookList(safeHooks.sync(), collector, voidPrograms);

        // 2. Build frozen VarStore slot layout template covering all statically known v.* names.
        VarStore layoutTemplate = VarStore.createLayoutTemplate(collector.variables);

        // 3. Eagerly compile and pre-bind bytecode streams and fused timeline batches.
        for (MolangProgram p : numPrograms) {
            p.precompile(true, false, false, layoutTemplate, safeFunctions);
        }
        for (MolangProgram p : valPrograms) {
            p.precompile(false, true, false, layoutTemplate, safeFunctions);
        }
        for (MolangProgram p : voidPrograms) {
            p.precompile(false, false, true, layoutTemplate, safeFunctions);
        }
        for (PoseAnimationLibrary.Event event : multiInstructionEvents) {
            MolangBytecode batch = event.fusedBatch();
            if (batch != null) {
                batch.prebind(layoutTemplate, safeFunctions);
            }
        }

        ParallelSafetyReport safety = ParallelSafetyAnalyzer.buildReport(collector);
        return new ModelProgramInventory(
                fingerprint,
                library,
                safeControllers,
                safeCoded,
                safeFunctions,
                safeHooks,
                safety,
                layoutTemplate);
    }

    private static void collectScalar(
            PoseAnimationLibrary.Scalar scalar,
            String scope,
            MolangProgram.ProgramMetadataCollector collector,
            List<MolangProgram> numPrograms) {
        if (scalar != null && scalar.expression() != null) {
            collector.collect(scalar.expression(), scope);
            numPrograms.add(scalar.expression());
        }
    }

    private static void collectVector(
            PoseAnimationLibrary.Vector vec,
            MolangProgram.ProgramMetadataCollector collector,
            List<MolangProgram> numPrograms) {
        if (vec == null) return;
        collectScalar(vec.x(), "", collector, numPrograms);
        collectScalar(vec.y(), "", collector, numPrograms);
        collectScalar(vec.z(), "", collector, numPrograms);
    }

    private static void collectTrack(
            PoseAnimationLibrary.Track track,
            MolangProgram.ProgramMetadataCollector collector,
            List<MolangProgram> numPrograms) {
        if (track == null) return;
        for (PoseAnimationLibrary.Key key : track.keys()) {
            collectVector(key.pre(), collector, numPrograms);
            if (key.post() != key.pre()) {
                collectVector(key.post(), collector, numPrograms);
            }
        }
    }

    private static void collectPoseController(
            String scope,
            PoseControllerDefinition controller,
            MolangProgram.ProgramMetadataCollector collector,
            List<MolangProgram> numPrograms,
            List<MolangProgram> voidPrograms) {
        for (ControllerDefinition.State state : controller.graph.states().values()) {
            for (ControllerDefinition.ClipBinding binding : state.animations()) {
                if (binding.weight() != null) {
                    collector.collect(binding.weight(), scope);
                    numPrograms.add(binding.weight());
                }
            }
            for (ControllerDefinition.Transition transition : state.transitions()) {
                if (transition.condition() != null) {
                    collector.collect(transition.condition(), scope);
                    numPrograms.add(transition.condition());
                }
            }
            for (MolangProgram entry : state.onEntry()) {
                collector.collect(entry, scope);
                voidPrograms.add(entry);
            }
            for (MolangProgram exit : state.onExit()) {
                collector.collect(exit, scope);
                voidPrograms.add(exit);
            }
        }
    }

    private static void collectHookList(
            List<MolangProgram> programs,
            MolangProgram.ProgramMetadataCollector collector,
            List<MolangProgram> voidPrograms) {
        for (MolangProgram p : programs) {
            collector.collect(p, "");
            voidPrograms.add(p);
        }
    }

    public String fingerprint() { return fingerprint; }
    public PoseAnimationLibrary library() { return library; }
    public Map<String, PoseControllerDefinition> controllers() { return controllers; }
    public List<CodedControllerDefinition> codedControllers() { return codedControllers; }
    public Map<String, MolangProgram> functions() { return functions; }
    public MolangHooks hooks() { return hooks; }
    public ParallelSafetyReport parallelSafety() { return parallelSafety; }
    public boolean isParallelSafe() { return parallelSafety.parallelSafe(); }
    public Set<String> variableNames() { return variableNames; }
    public Set<MolangBindings.Call> literalHostCalls() { return literalHostCalls; }

    /**
     * Returns all statically discovered literal host calls projected into the given controller
     * scope (in addition to unscoped calls) so callers can pre-sample {@link MolangBindings}
     * without first-frame retry storms.
     */
    public Set<MolangBindings.Call> literalHostCallsForScope(String controllerScope) {
        if (controllerScope == null || controllerScope.isEmpty() || literalHostCalls.isEmpty()) {
            return literalHostCalls;
        }
        Set<MolangBindings.Call> scoped = new LinkedHashSet<>(literalHostCalls.size() * 2);
        for (MolangBindings.Call call : literalHostCalls) {
            scoped.add(call);
            if (call.controllerScope().isEmpty()) {
                scoped.add(new MolangBindings.Call(call.name(), call.arguments(), call.occurrence(), controllerScope));
            }
        }
        return Set.copyOf(scoped);
    }

    /**
     * Creates a fresh entity-scoped {@link MolangVariableScope} pre-seeded with this model's
     * immutable {@link VarStore} slot layout template so frame 0 hits pre-bound bytecode slots.
     */
    public MolangVariableScope createVariableScope() {
        return new MolangVariableScope(varLayoutTemplate);
    }

    /** Returns the number of pre-allocated variable slots in the shared layout template. */
    public int preallocatedVariableSlotCount() {
        return variableNames.size();
    }
}
