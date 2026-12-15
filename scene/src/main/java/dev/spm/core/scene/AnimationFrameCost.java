package dev.spm.core.scene;

import java.util.List;

/**
 * Lightweight immutable cost snapshot for one collection evaluation. Controller charges and
 * timeline clip charges are linked but not additive with each other: timeline execution happens
 * inside its owning controller, so {@code totalChargedSteps} is the authoritative debit and
 * {@code engineChargedSteps = total - sum(controllers)} is kernel work outside controllers
 * (hooks, mixing, effect serialization, engine checks). Timeline clips are separately classified
 * and measured for hosts that schedule simulations; effect-bearing clips always have
 * {@code purePhysics=false} and are never candidates for cycle dropping.
 */
public record AnimationFrameCost(long frameId, long generation, long step, long advanceSteps,
                                 long dueSteps, long droppedSteps, long totalChargedSteps,
                                 long controllerChargedSteps, long engineChargedSteps,
                                 boolean degraded, boolean recoverySkipped, long recoveredSkippedSteps,
                                 List<AnimationProgramCost> controllers,
                                 List<TimelineBudget.ClipUsage> timelines) {
    public AnimationFrameCost {
        controllers = List.copyOf(controllers);
        timelines = List.copyOf(timelines);
    }
}
