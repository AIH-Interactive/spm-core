package dev.spm.core.scene;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cost policy for animation <em>timeline</em> scripts (the per-step instruction lists a pack attaches
 * to a looping clip through {@code timeline}).
 *
 * <p>Why a policy exists at all: a YSM-style ribbon/cloth simulation is authored as a clip whose
 * length is shorter than one 60 Hz step (the reference packs use {@code animation_length = 0.01}) and
 * whose whole instruction list sits at {@code t = 0}. Every step therefore re-runs the complete list —
 * that is the intended semantics, it is how the chain is integrated. A pack that integrates 96
 * chains in one list reaches ~11 000 statements per step, which is 11 000 Molang statements every
 * 16 ms no matter what the rest of the model costs. 火花 v1.0 is exactly that shape: 10 938 timeline
 * statements, and 97 % of a 150 531-step frame budget while the rest of the model costs 5 698 steps.
 *
 * <p>The reference runtime (YesSteveModel) keeps such a pack "slow but never stuck": an update that
 * cannot be afforded is <b>skipped</b> and the skipped period is <b>not replayed</b>
 * ({@code docs/product-decisions/decisions/animation-sampling.md}: "动画呈现更新频率与网络到达频率
 * 解耦，可按对象与成本调节" / "单次更新完全跳过的周期不补发指令"). This class implements the same
 * rule for the only case where skipping is semantically sound: a looping clip shorter than one step,
 * whose cycles are identical by construction. A cycle that is not run is dropped, never queued.
 *
 * <p>Everything else — any clip at least one step long, and every non-looping clip — is untouched:
 * dropping a cycle of such a clip would lose authored events (sounds, particles), which is a
 * behaviour change, not an optimisation.
 */
public final class TimelineBudget {
    /**
     * Default ceiling for how many timeline instructions one clip may execute per 60 Hz step before it
     * is spread over several steps.
     *
     * <p>Derivation: a well-behaved ribbon script is a few hundred statements; 4 000 leaves such a
     * pack at the full 60 Hz. 火花's 10 938-statement script lands on one update every 3rd step
     * (20 Hz) — measured at 2.6 ms/frame before, 0.9 ms/frame after, with the chain still visibly
     * alive. Raising this value trades frame time for update rate; 0 disables the budget entirely
     * (every step runs every script, the pre-1.3.18 behaviour).
     */
    public static final int DEFAULT_INSTRUCTIONS_PER_STEP = 4_000;

    /** Hard ceiling on the spread factor, so a pathological pack cannot drop below ~7 Hz. */
    public static final int MAX_DIVISOR = 8;

    private static volatile int instructionsPerStep = DEFAULT_INSTRUCTIONS_PER_STEP;
    private static volatile long adaptiveStepsPerStep;

    private TimelineBudget() { }

    /** Instructions one clip may execute per step; {@code <= 0} means "no budget". */
    public static int instructionsPerStep() { return instructionsPerStep; }

    /**
     * Host-facing knob. The value is global because it is a rendering-cost policy, not model data;
     * a host reads it once from its own configuration.
     */
    public static void instructionsPerStep(int value) {
        instructionsPerStep = Math.max(0, value);
    }

    /** Restores {@link #DEFAULT_INSTRUCTIONS_PER_STEP}. */
    public static void reset() { instructionsPerStep = DEFAULT_INSTRUCTIONS_PER_STEP; adaptiveStepsPerStep = 0; }

    /**
     * How many steps one budgeted script's cycle is spread over, {@code 1} when the clip fits.
     *
     * @param instructions instruction count of the clip's whole timeline
     */
    public static int divisorFor(int instructions) {
        int budget = instructionsPerStep;
        if (budget <= 0 || instructions <= budget) return 1;
        int divisor = (instructions + budget - 1) / budget;
        return Math.min(MAX_DIVISOR, Math.max(1, divisor));
    }

    /**
     * Cost-based divisor used by adaptive pure-physics scheduling. {@code chargedSteps} is an
     * observed {@code ScriptBudget} debit (not a count of authored statements); only clips
     * statically proven by {@link TimelinePurity} may be spread. A non-positive budget or a mixed
     * clip returns 1, so effects, host calls, keyframes and authored state never get skipped.
     */
    public static int divisorForCost(long chargedSteps, boolean purePhysics, long budgetSteps) {
        if (!purePhysics || budgetSteps <= 0 || chargedSteps <= budgetSteps) return 1;
        long divisor = (chargedSteps - 1) / budgetSteps + 1;
        return (int) Math.min(MAX_DIVISOR, Math.max(1L, divisor));
    }

    /**
     * Enables measured-cost spreading for statically pure physics clips. The unit is interpreter
     * charge steps per executed update; {@code <= 0} disables adaptive spreading. The legacy
     * instruction-count policy remains independently controlled by {@link #instructionsPerStep(int)}.
     * Both ceilings combine conservatively (the larger divisor wins).
     */
    public static void adaptiveStepsPerStep(long steps) {
        if (steps < 0) throw new IllegalArgumentException("Adaptive step budget must be nonnegative");
        adaptiveStepsPerStep = steps;
    }

    public static long adaptiveStepsPerStep() { return adaptiveStepsPerStep; }

    /** Immutable per-clip accounting exposed to hosts for scheduling and diagnostics. */
    public record ClipUsage(String programId, boolean purePhysics, long executions, long skipped,
                            long totalChargedSteps, long lastChargedSteps, long ewmaChargedSteps, int lastDivisor) {
        public ClipUsage {
            if (programId == null) throw new NullPointerException("programId");
            if (executions < 0 || skipped < 0 || totalChargedSteps < 0 || lastChargedSteps < 0
                    || ewmaChargedSteps < 0 || lastDivisor < 1) throw new IllegalArgumentException("Invalid clip usage");
        }
    }

    /**
     * Per-collection measured-cost ledger. It is shared by every overlay of one owner's evaluation
     * and is independent of other entities, so equal clip names in different models never learn
     * each other's cost. {@link #snapshot()} returns only immutable copies.
     */
    public static final class Planner {
        private static final class Usage {
            boolean pure;
            long executions;
            long skipped;
            long total;
            long last;
            long ewma;
            int divisor = 1;
        }
        private final Map<String, Usage> usages = new LinkedHashMap<>();
        private final IdentityHashMap<PoseAnimationLibrary.Clip, Boolean> purity = new IdentityHashMap<>();

        boolean purePhysics(PoseAnimationLibrary.Clip clip) {
            return purePhysics(clip, Map.of());
        }

        boolean purePhysics(PoseAnimationLibrary.Clip clip, Map<String, MolangProgram> functions) {
            Boolean cached = purity.get(clip);
            if (cached == null) {
                cached = TimelinePurity.isPurePhysics(clip, functions);
                purity.put(clip, cached);
            }
            return cached;
        }

        int divisorFor(String programId, int instructions, boolean pure, long step) {
            int divisor = TimelineBudget.divisorFor(instructions);
            long adaptiveBudget = adaptiveStepsPerStep;
            if (adaptiveBudget > 0 && pure) {
                Usage usage = usages.get(programId);
                long measured = usage == null ? 0 : usage.ewma;
                divisor = Math.max(divisor, TimelineBudget.divisorForCost(measured, true, adaptiveBudget));
            }
            Usage usage = usages.computeIfAbsent(programId, key -> new Usage());
            usage.pure = pure;
            usage.divisor = divisor;
            return divisor;
        }

        void recordDivisor(String programId, boolean pure, int divisor) {
            Usage usage = usages.computeIfAbsent(programId, key -> new Usage());
            usage.pure = pure;
            usage.divisor = Math.max(1, divisor);
        }

        void record(String programId, boolean pure, long chargedSteps, boolean executed) {
            Usage usage = usages.computeIfAbsent(programId, key -> new Usage());
            usage.pure = pure;
            if (!executed) {
                usage.skipped++;
                return;
            }
            usage.executions++;
            usage.last = Math.max(0, chargedSteps);
            usage.total = Math.addExact(usage.total, Math.max(0, chargedSteps));
            usage.ewma = usage.executions == 1 ? usage.last : (usage.ewma * 7 + usage.last) / 8;
        }

        /** Immutable snapshot of all measured clips in stable first-seen order. */
        public synchronized List<ClipUsage> snapshot() {
            List<ClipUsage> result = new ArrayList<>(usages.size());
            for (Map.Entry<String, Usage> entry : usages.entrySet()) {
                Usage usage = entry.getValue();
                result.add(new ClipUsage(entry.getKey(), usage.pure, usage.executions, usage.skipped,
                        usage.total, usage.last, usage.ewma, usage.divisor));
            }
            return List.copyOf(result);
        }
    }
}
