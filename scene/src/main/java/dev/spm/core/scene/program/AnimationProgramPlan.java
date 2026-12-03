package dev.spm.core.scene.program;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.spm.core.scene.MolangProgram;

/**
 * Immutable, model-local proof result and the executable statements it proves.
 *
 * <p>Unlike the host record this one holds kernel {@link MolangProgram} values, so an accepted plan
 * is executed without a second parse; the source text stays available in the analyzer input. A plan
 * carries no model name, no asset identity and no fingerprint: two clips that are structurally
 * identical produce equal-shaped plans and independent instances.
 */
public record AnimationProgramPlan(
        String resource,
        String animationName,
        double period,
        List<MolangProgram> statements,
        Set<String> reads,
        Set<String> writes,
        Set<String> physicsNodes,
        Map<String, String> inputs,
        Map<String, String> times,
        List<MolangProgram> poseExpressions,
        Phase phase,
        Recovery recovery) {

    /** Where in the frame the program runs; the only proven phase is the timeline start. */
    public enum Phase { TIMELINE_START }

    /** How a discontinuity is handled: every scalar output is overwritten and physics is rebuilt. */
    public enum Recovery { REBUILD_PHYSICS_AND_OVERWRITE }

    public AnimationProgramPlan {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(animationName, "animationName");
        if (!Double.isFinite(period) || period <= 0) {
            throw new IllegalArgumentException("Plan period must be finite and positive");
        }
        Objects.requireNonNull(statements, "statements");
        for (MolangProgram statement : statements) {
            Objects.requireNonNull(statement, "statement");
        }
        statements = List.copyOf(statements);
        reads = Set.copyOf(Objects.requireNonNull(reads, "reads"));
        writes = Set.copyOf(Objects.requireNonNull(writes, "writes"));
        physicsNodes = Set.copyOf(Objects.requireNonNull(physicsNodes, "physicsNodes"));
        inputs = Map.copyOf(Objects.requireNonNull(inputs, "inputs"));
        times = Map.copyOf(Objects.requireNonNull(times, "times"));
        Objects.requireNonNull(poseExpressions, "poseExpressions");
        for (MolangProgram expression : poseExpressions) {
            Objects.requireNonNull(expression, "pose expression");
        }
        poseExpressions = List.copyOf(poseExpressions);
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(recovery, "recovery");
    }

    /** Per-clip analysis result; an accepted diagnostic has no reasons and produced a plan. */
    public record Diagnostic(
            String resource,
            double period,
            Set<String> reads,
            Set<String> writes,
            Set<String> physicsNodes,
            Phase phase,
            List<String> reasons) {

        public Diagnostic {
            Objects.requireNonNull(resource, "resource");
            reads = Set.copyOf(Objects.requireNonNull(reads, "reads"));
            writes = Set.copyOf(Objects.requireNonNull(writes, "writes"));
            physicsNodes = Set.copyOf(Objects.requireNonNull(physicsNodes, "physicsNodes"));
            Objects.requireNonNull(phase, "phase");
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
        }

        public boolean accepted() {
            return this.reasons.isEmpty();
        }
    }
}
