package dev.spm.core.scene.program;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.scene.MolangBindings;
import dev.spm.core.scene.MolangContext;
import dev.spm.core.scene.MolangProgram;
import dev.spm.core.scene.MolangValue;
import dev.spm.core.scene.SceneInputs;
import dev.spm.core.scene.ScriptBudget;

/**
 * Instance-owned writer for one accepted plan: fixed steps publish one complete immutable snapshot
 * of every scalar output and every pose channel, and a step that cannot be serviced keeps the
 * previous snapshot instead of publishing a partial one.
 *
 * <p>Foreign dependencies of the host version are gone: no entity, no level, no render type, no
 * generation handshake beyond the caller's own. What the host did inline is now two explicit calls
 * — {@link #recordInput} for the 20 Hz input observations that give {@code q.*} inputs a history,
 * and {@link #invalidateAndRecover()} for the discontinuities the host detected itself (dimension
 * change, teleport over eight blocks, entity replacement).
 *
 * <p>History discipline: inputs are sample-and-hold for at most one step ({@code 0.05 s}); a step
 * whose inputs are absent is not extrapolated, it forces a recovery step. Poses keep their identity
 * with the plan's compiled expression, so a pose map survives a snapshot without re-lookup.
 */
public final class AnimationProgramRuntime {

    /** Budget for one step; large enough for a whole timeline, bounded so a bad program cannot hang. */
    private static final long STEP_BUDGET = 2_000_000L;

    private static final int STEP_BUDGET_DEPTH = 64;

    private final AnimationProgramPlan plan;
    private final BoundedStepClock clock;
    private final ProgramLogger logger;
    private final Map<String, MolangValue> state = new LinkedHashMap<>();
    private final NavigableMap<Double, Map<String, Double>> history = new TreeMap<>();
    private final double historyWindow;
    private volatile Snapshot snapshot;
    private long generation;
    private boolean closed;
    private double observed = Double.NEGATIVE_INFINITY;
    private double lifeOffset;
    private boolean trace;

    /** One published program step; {@code variables} and {@code poses} are complete, never partial. */
    public record Snapshot(
            long generation,
            long step,
            double time,
            Map<String, MolangValue> variables,
            Map<MolangProgram, Float> poses,
            boolean recovery) {

        public Snapshot {
            variables = Map.copyOf(variables);
            poses = Map.copyOf(poses);
        }
    }

    /** One executed step, handed to {@link #evaluate} and quoted by diagnostics. */
    public record Step(
            long generation,
            long id,
            double time,
            double dt,
            boolean recovery,
            Map<String, Double> inputs) {
    }

    public AnimationProgramRuntime(AnimationProgramPlan plan, long generation) {
        this(plan, generation, ProgramLogger.noop());
    }

    public AnimationProgramRuntime(AnimationProgramPlan plan, long generation, ProgramLogger logger) {
        this.plan = Objects.requireNonNull(plan, "plan");
        this.clock = new BoundedStepClock(plan.period());
        this.historyWindow = Math.max(.1, plan.period() * 8 + .05);
        this.logger = Objects.requireNonNull(logger, "logger");
        this.generation = generation;
    }

    public AnimationProgramPlan plan() {
        return this.plan;
    }

    public synchronized boolean closed() {
        return this.closed;
    }

    public long generation() {
        return this.generation;
    }

    /** Enables the {@code [SM-PROGRAM-STEP]} trace on recovery steps and every sixtieth step. */
    public synchronized void trace(boolean enabled) {
        this.trace = enabled;
    }

    public Snapshot snapshot() {
        return this.snapshot;
    }

    /**
     * Records one observation of the plan's inputs. An observation that misses a required input is
     * ignored; history older than the plan's window is dropped so a stale input can never be reused.
     */
    public synchronized void recordInput(double time, Map<String, Double> values) {
        if (this.closed || !Double.isFinite(time)
                || !values.keySet().containsAll(this.plan.inputs().keySet())) {
            return;
        }
        this.history.putIfAbsent(time, Map.copyOf(values));
        this.history.headMap(time - this.historyWindow, false).clear();
    }

    private Map<String, Double> inputAt(double time) {
        if (this.plan.inputs().isEmpty()) {
            return Map.of();
        }
        var entry = this.history.floorEntry(time + 1e-9);
        return entry != null && time - entry.getKey() <= .05000001 ? entry.getValue() : null;
    }

    /**
     * Advances to {@code time} and publishes every step the plan can service.
     *
     * <p>{@code expectedGeneration} is the caller's lease: a retired generation cannot advance a
     * replacement runtime. {@code lifeOffset} places {@code q.life_time} against the clip's own
     * start and is ignored when not finite.
     */
    public synchronized void advance(double time, long expectedGeneration, double lifeOffset) {
        if (this.closed || this.generation != expectedGeneration
                || !Double.isFinite(time) || time < this.observed) {
            return;
        }
        if (Double.isFinite(lifeOffset)) {
            this.lifeOffset = lifeOffset;
        }
        this.observed = time;
        Snapshot current = this.snapshot;
        if (current != null && time > current.time()) {
            for (int offset = 1; offset <= BoundedStepClock.MAX_STEPS; offset++) {
                double next = current.time() + this.plan.period() * offset;
                if (next > time + 1e-9) {
                    break;
                }
                if (inputAt(next) == null) {
                    this.clock.recoverOnNextAdvance();
                    break;
                }
            }
        }
        this.clock.advanceFrame(time, (id, acceptedTime, dt, recovery) -> {
            if (this.closed || this.generation != expectedGeneration) {
                return;
            }
            Map<String, Double> inputs = inputAt(acceptedTime);
            if (inputs == null) {
                this.clock.recoverOnNextAdvance();
                return;
            }
            Snapshot next;
            try {
                next = evaluate(new Step(expectedGeneration, id, acceptedTime, dt, recovery, inputs));
            } catch (RuntimeException exception) {
                this.clock.recoverOnNextAdvance();
                this.logger.warnFailure("[SM-PROGRAM] Holding snapshot after failed step: {}", exception,
                        this.plan.resource());
                return;
            }
            if (!this.closed && this.generation == expectedGeneration && next != null
                    && next.generation() == this.generation) {
                this.snapshot = next;
            }
        });
    }

    /** Publishes the current snapshot's variables into a host-owned variable map. */
    public synchronized void publish(Map<String, MolangValue> adhocVariables) {
        Snapshot ready = this.snapshot;
        if (this.closed || ready == null || ready.generation() != this.generation) {
            return;
        }
        ready.variables().forEach(adhocVariables::put);
    }

    /** Drops input history and forces one recovery step; the host calls this on teleports. */
    public synchronized void invalidateAndRecover() {
        this.history.clear();
        this.clock.recoverOnNextAdvance();
    }

    /**
     * Evaluates one step. Package-visible so a test can drive the evaluator directly; the ordinary
     * path is {@link #advance}. Returns {@code null} when the step must not be published.
     */
    Snapshot evaluate(Step step) {
        if (step.recovery()) {
            this.state.clear();
        }
        Map<String, Double> queries = new HashMap<>();
        step.inputs().forEach((key, value) -> queries.put(normalizeQueryKey(key), value));
        double lifeTime = step.time() + this.lifeOffset;
        this.plan.times().forEach((variable, domain) -> {
            double time = "anim_time".equals(domain) ? 0.0 : lifeTime;
            queries.put(normalizeQueryKey(variable), time);
            queries.put(domain, time);
        });
        SceneInputs inputs = new SceneInputs(queries, MolangBindings.empty(), false, SceneInputs.SyncMode.NONE);
        MolangContext context = new MolangContext(inputs, this.state, Map.of(),
                new ScriptBudget(STEP_BUDGET, STEP_BUDGET_DEPTH, new CancellationToken()));

        long health = PoseScalarGuard.sequence();
        for (MolangProgram statement : this.plan.statements()) {
            try {
                statement.evaluateValue(context);
            } catch (RuntimeException ignored) {
                // A failing statement leaves its outputs unwritten; the overwrite proof turns that
                // into a zero for this step, exactly as the host wrapper did.
            }
        }
        Map<String, MolangValue> written = context.typedVariables();
        this.state.clear();
        this.state.putAll(written);

        Map<String, MolangValue> variables = new LinkedHashMap<>();
        for (String name : this.plan.writes()) {
            MolangValue value = written.get(name);
            if (value == null) {
                value = MolangValue.number(0.0);
            }
            if (!(value instanceof MolangValue.TextValue) && !(value instanceof MolangValue.BooleanValue)
                    && !Double.isFinite(value.number())) {
                this.clock.recoverOnNextAdvance();
                return null;
            }
            variables.put(name, value);
        }
        Map<MolangProgram, Float> poses = new IdentityHashMap<>();
        for (MolangProgram expression : this.plan.poseExpressions()) {
            float value;
            try {
                double result = expression.evaluate(context);
                value = Double.isFinite(result) ? (float) result : 0f;
            } catch (RuntimeException ignored) {
                value = 0f;
            }
            if (!Float.isFinite(value)) {
                this.clock.recoverOnNextAdvance();
                return null;
            }
            poses.put(expression, value);
        }
        if (health != PoseScalarGuard.sequence()) {
            this.clock.recoverOnNextAdvance();
            return null;
        }
        if (this.trace && (step.recovery() || step.id() % 60 == 0)) {
            this.logger.info(
                    "[SM-PROGRAM-STEP] program={} generation={} step={} t={} dt={} recovery={} values={}",
                    this.plan.resource(), this.generation, step.id(), step.time(), step.dt(),
                    step.recovery(), variables);
        }
        return new Snapshot(this.generation, step.id(), step.time(), variables, poses, step.recovery());
    }

    private static String normalizeQueryKey(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.startsWith("query.")) {
            return lower.substring(6);
        }
        if (lower.startsWith("q.")) {
            return lower.substring(2);
        }
        return lower;
    }

    /** Retires the runtime: its generation moves and every published snapshot is dropped. */
    public synchronized void close() {
        this.closed = true;
        this.generation++;
        this.snapshot = null;
        this.state.clear();
        this.history.clear();
    }

    /** Snapshot variables in a stable, host-friendly form; empty before the first accepted step. */
    public synchronized Map<String, MolangValue> variables() {
        Snapshot ready = this.snapshot;
        return ready == null ? Map.of() : ready.variables();
    }

    /** Pose channels keyed by the plan's compiled expression; empty before the first accepted step. */
    public synchronized Map<MolangProgram, Float> poses() {
        Snapshot ready = this.snapshot;
        return ready == null ? Map.of() : ready.poses();
    }

    /** Number of recorded input observations; diagnostics only. */
    public synchronized int historySize() {
        return this.history.size();
    }

    /** True when a recovery step is pending. */
    public synchronized boolean recoveryPending() {
        return this.clock.recoveryPending();
    }
}
