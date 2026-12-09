package dev.spm.core.scene;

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
    public static void reset() { instructionsPerStep = DEFAULT_INSTRUCTIONS_PER_STEP; }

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
}
