package dev.spm.core.scene;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Static concurrency safety analyzer for compiled {@link MolangProgram}s and model-level
 * {@link ModelProgramInventory} bundles.
 *
 * <p>Each entity instance owns its own {@link VarStore}, {@link MolangPhysics}, {@code RandomState},
 * and {@link ScriptBudget}. Therefore pure Molang expressions, {@code v.*}/{@code t.*}/{@code c.*}
 * state, {@code fn.*} calls, built-in physics/effects, and literal host calls pre-sampled into an
 * immutable {@link MolangBindings} snapshot are all safe for entity-parallel batch evaluation.
 * Dynamic host calls whose arguments depend on runtime expressions require runtime host
 * {@link MolangBindings.Provider} callbacks and are marked non-parallel-safe.</p>
 */
public final class ParallelSafetyAnalyzer {
    private ParallelSafetyAnalyzer() { }

    /** Analyzes a single compiled {@link MolangProgram}. */
    public static ParallelSafetyReport analyze(MolangProgram program) {
        Objects.requireNonNull(program, "program");
        MolangProgram.ProgramMetadataCollector collector = new MolangProgram.ProgramMetadataCollector();
        collector.collect(program, "");
        return buildReport(collector);
    }

    /** Returns {@code true} when the program has no dynamic host callbacks or opaque constructs. */
    public static boolean isParallelSafe(MolangProgram program) {
        return analyze(program).parallelSafe();
    }

    /** Returns the precomputed parallel-safety report of a compiled {@link ModelProgramInventory}. */
    public static ParallelSafetyReport analyze(ModelProgramInventory inventory) {
        Objects.requireNonNull(inventory, "inventory");
        return inventory.parallelSafety();
    }

    /** Returns {@code true} when all programs in the inventory are statically parallel-safe. */
    public static boolean isParallelSafe(ModelProgramInventory inventory) {
        return Objects.requireNonNull(inventory, "inventory").isParallelSafe();
    }

    /**
     * Checks whether a model inventory together with a frame's {@link SceneInputs} can be evaluated
     * off the main thread without invoking runtime dynamic host callbacks.
     */
    public static boolean isParallelSafe(ModelProgramInventory inventory, SceneInputs inputs) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(inputs, "inputs");
        if (!inventory.isParallelSafe()) return false;
        return inputs.bindings().dynamicCalls().isEmpty();
    }

    static ParallelSafetyReport buildReport(MolangProgram.ProgramMetadataCollector collector) {
        Set<String> reasons = new LinkedHashSet<>(collector.opaqueReasons);
        if (!collector.dynamicHostCalls.isEmpty()) {
            for (String call : collector.dynamicHostCalls) {
                reasons.add("dynamic_host_call:" + call);
            }
        }
        boolean safe = reasons.isEmpty();
        return new ParallelSafetyReport(
                safe,
                reasons,
                collector.variables,
                collector.queries,
                collector.functions,
                collector.literalHostCalls,
                collector.dynamicHostCalls,
                collector.usesPhysicsFilters,
                collector.usesEffects);
    }
}
