package dev.spm.core.scene;

import java.util.Set;

/**
 * Immutable static analysis summary describing whether a compiled Molang program or model-level
 * {@link ModelProgramInventory} can be evaluated concurrently across distinct entity instances
 * without unsynchronized shared mutable state or runtime host callbacks.
 */
public record ParallelSafetyReport(
        boolean parallelSafe,
        Set<String> reasons,
        Set<String> referencedVariables,
        Set<String> referencedQueries,
        Set<String> referencedFunctions,
        Set<MolangBindings.Call> literalHostCalls,
        Set<String> dynamicHostCalls,
        boolean usesPhysicsFilters,
        boolean usesEffects) {

    public ParallelSafetyReport {
        reasons = Set.copyOf(reasons);
        referencedVariables = Set.copyOf(referencedVariables);
        referencedQueries = Set.copyOf(referencedQueries);
        referencedFunctions = Set.copyOf(referencedFunctions);
        literalHostCalls = Set.copyOf(literalHostCalls);
        dynamicHostCalls = Set.copyOf(dynamicHostCalls);
    }

    public boolean isParallelSafe() {
        return parallelSafe;
    }
}
