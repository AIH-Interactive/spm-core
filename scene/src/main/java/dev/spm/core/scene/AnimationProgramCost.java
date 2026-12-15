package dev.spm.core.scene;

/**
 * Immutable per-controller charge for one evaluated frame. {@code chargedSteps} is the actual
 * aggregate {@link ScriptBudget} debit (including interpreter nodes, hook/engine charges made while
 * that controller ran, and a failed attempt's consumed allowance); it is never a static estimate.
 * When a controller exceeded its independent quota, {@code degraded} is true and {@code skipped}
 * tells whether this frame executed it at all (quarantined attempts are skipped).
 */
public record AnimationProgramCost(String programId, Kind kind, long chargedSteps, long executions,
                                   long skipped, boolean purePhysics, boolean degraded) {
    public enum Kind { CONTROLLER, TIMELINE }
    public AnimationProgramCost {
        if (programId == null) throw new NullPointerException("programId");
        if (kind == null) throw new NullPointerException("kind");
        if (chargedSteps < 0 || executions < 0 || skipped < 0) throw new IllegalArgumentException("Negative program cost");
    }
}
