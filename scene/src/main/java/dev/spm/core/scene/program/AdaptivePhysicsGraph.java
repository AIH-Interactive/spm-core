package dev.spm.core.scene.program;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One program's adaptive filter graph: first-order followers and second-order springs keyed by
 * program-owned node identity, advanced by the program clock and rebuilt at the current target
 * whenever the clock jumps further than the solver can integrate.
 *
 * <p>Identity rules, carried over from the host solver so trajectories stay comparable:
 * a first-order node is shared across bones on purpose (its key is {@code (kind, generation, name)}),
 * a second-order node is isolated per bone scope ({@code (kind, generation, scope, name)}) because
 * springs are authored per limb. {@code clear()} bumps the generation, so a retired generation can
 * never advance a replacement node.
 *
 * <p>Recovery is a rebuild, not an integration: a step whose distance from the node's previous
 * time is negative or wider than {@link #RECOVERY_SECONDS} re-creates the filter at the current
 * input, which removes the stale velocity a teleport or a paused program would otherwise inject.
 * Nodes untouched for longer than {@link #STALE_SECONDS} are dropped on a periodic sweep.
 *
 * <p>Capacity is bounded at {@link #MAX_NODES}, the same ceiling {@code MolangPhysics} uses. A graph
 * that reaches the ceiling evicts its least recently touched nodes to admit the new request — the
 * request is never silently dropped — and reports that once through {@link ProgramLogger}. The bound
 * matters because a YSM model can carry a thousand bones and a hundred physics channels; an
 * unbounded map keyed by authored node names is a memory bomb.
 *
 * <p>The threads that share an instance are the program's own; the bone scope stack is therefore
 * instance state, not a process-wide thread local.
 *
 * <h2>Division of labour with {@code MolangPhysics}</h2>
 *
 * <p>Two filter implementations coexist in the kernel on purpose, and the split is a contract, not
 * an accident:
 *
 * <ul>
 *   <li>{@code dev.spm.core.scene.MolangPhysics} (package-private, owned by {@code MolangContext})
 *       serves <em>Molang evaluation</em>: {@code ysm.first_order}/{@code ysm.second_order} calls
 *       inside scripts. It integrates on the context clock, clamps a second-order frequency to
 *       {@code [0, 0.001..5]}, subsamples by a stable-step budget, and caps filters at 4096.</li>
 *   <li>This class serves the <em>host sampling path</em>: render/tick-driven sampling of authored
 *       node names (and {@link KipfelSimulation}'s operators). It never sees a Molang expression;
 *       it is keyed by node identity, rebuilt at discontinuities, evicts stale nodes after 30
 *       seconds, and caps nodes at {@link #MAX_NODES}.</li>
 * </ul>
 *
 * <p>Recovery semantics differ by design: this graph <em>rebuilds</em> a node when the gap exceeds
 * {@link #RECOVERY_SECONDS} (eight sixtieths of a second), while {@code MolangPhysics}
 * <em>integrates</em> every advance of its context clock and rejects non-monotonic time instead. The
 * capacity ceiling is now aligned (both 4096); the arithmetic is intentionally the same shape
 * (first order clamps its step to the response, second order substeps by the stable-step bound) but
 * this graph keeps the host's float32 parameterisation while {@code MolangPhysics} works in doubles.
 *
 * <p><strong>Unifying the two into one routed filter service is deferred to 1.4.x.</strong> The
 * seam is {@code MolangContext}'s physics field, which is internal to the {@code scene} root
 * package: routing script calls into this graph needs a {@code MolangBindings}/hook seam that does
 * not exist yet, and changing it would touch packages other work owns. Until then a program's
 * script-level {@code ysm.*_order} calls and the host's sampled nodes are numerically independent.</p>
 */
public final class AdaptivePhysicsGraph {

    /** Longest gap a node may integrate across; wider gaps rebuild at the current input. */
    public static final double RECOVERY_SECONDS = 8.0 / 60.0;

    /** Age after which an untouched node is dropped; the host used a literal 30 seconds. */
    public static final double STALE_SECONDS = 30.0;

    /** Sweep cadence in steps; the host swept every 256 steps. */
    public static final int STALE_SWEEP_INTERVAL = 256;

    /** Node ceiling, aligned with {@code MolangPhysics}'s filter ceiling. */
    public static final int MAX_NODES = 4096;

    /** How many evicted node identities a capacity warning quotes. */
    private static final int CAPACITY_WARNING_SAMPLES = 3;

    private enum Kind { FIRST, SECOND }

    private record Key(Kind kind, long generation, Integer scope, int name) implements Comparable<Key> {
        @Override
        public int compareTo(Key other) {
            int byKind = Integer.compare(this.kind.ordinal(), other.kind.ordinal());
            if (byKind != 0) {
                return byKind;
            }
            int byGeneration = Long.compare(this.generation, other.generation);
            if (byGeneration != 0) {
                return byGeneration;
            }
            int byScope = Integer.compare(
                    this.scope == null ? Integer.MIN_VALUE : this.scope,
                    other.scope == null ? Integer.MIN_VALUE : other.scope);
            return byScope != 0 ? byScope : Integer.compare(this.name, other.name);
        }

        /** Stable, log-friendly spelling: {@code FIRST:name} or {@code SECOND:scope:name}. */
        String describe() {
            return this.kind + (this.scope == null ? ":" : ":" + this.scope + ":") + this.name;
        }
    }

    private static final class Node {
        Filter physics;
        long step;
        double time;

        Node(Filter physics, long step, double time) {
            this.physics = physics;
            this.step = step;
            this.time = time;
        }
    }

    private final Map<Key, Node> nodes = new HashMap<>();
    private final ArrayDeque<Integer> scopes = new ArrayDeque<>();
    private final ProgramLogger logger;
    private boolean capacityWarningEmitted;
    private boolean initialized;
    private double time;
    private long step;
    private long generation;
    private boolean recovery;

    /** A graph that reports nothing; the default for a headless program or a test. */
    public AdaptivePhysicsGraph() {
        this(ProgramLogger.noop());
    }

    /** A graph whose capacity warning reaches the host log exactly once. */
    public AdaptivePhysicsGraph(ProgramLogger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /** Program-owned time domain; solver and node identity remain unchanged. */
    public void updateSimulation(double seconds, boolean recovering) {
        if (!Double.isFinite(seconds)) {
            return;
        }
        if (!this.initialized) {
            this.initialized = true;
            this.time = seconds;
            this.recovery = true;
            return;
        }
        if (seconds == this.time && !recovering) {
            return;
        }
        this.time = seconds;
        this.recovery = recovering;
        this.step++;
    }

    /** Tick-domain entry point: {@code renderTicks / 20} is the program time. */
    public void update(double renderTicks) {
        if (!Double.isFinite(renderTicks)) {
            return;
        }
        double next = renderTicks / 20.0;
        if (!this.initialized) {
            this.initialized = true;
            this.time = next;
            this.recovery = true;
            return;
        }
        if (Double.compare(next, this.time) == 0) {
            return;
        }
        this.recovery = next < this.time || next - this.time > RECOVERY_SECONDS;
        this.time = next;
        this.step++;
        if ((this.step & (STALE_SWEEP_INTERVAL - 1)) == 0) {
            evictStale();
        }
    }

    private void evictStale() {
        Iterator<Node> iterator = this.nodes.values().iterator();
        while (iterator.hasNext()) {
            if (this.time - iterator.next().time > STALE_SECONDS) {
                iterator.remove();
            }
        }
    }

    /** First-order nodes are shared across bones; that sharing is intentional, not a collision. */
    public float sampleFirst(int name, float input, float response) {
        return sample(new Key(Kind.FIRST, this.generation, null, name), input, response, 0, 0);
    }

    /** Second-order nodes are isolated by the bone scope pushed by the caller. */
    public float sampleSecond(int name, float input, float frequency, float damping, float response) {
        return sample(new Key(Kind.SECOND, this.generation, this.scopes.peek(), name),
                input, frequency, damping, response);
    }

    /** Second-order sampling for a caller that owns the scope explicitly (no stack required). */
    public float sampleSecondScoped(int scope, int name, float input, float frequency, float damping,
                                    float response) {
        return sample(new Key(Kind.SECOND, this.generation, scope, name),
                input, frequency, damping, response);
    }

    private float sample(Key key, float input, float a, float b, float c) {
        Node node = this.nodes.get(key);
        if (node == null) {
            node = admit(key, input, a, b, c);
        } else if (node.step != this.step) {
            double dt = this.time - node.time;
            if (this.recovery || dt < 0 || dt > RECOVERY_SECONDS) {
                if (Float.isFinite(input)) {
                    node.physics = create(key.kind(), input, a, b, c);
                }
            } else {
                node.physics.setArgs(input, a, b, c);
                node.physics.update((float) dt);
            }
            node.step = this.step;
            node.time = this.time;
        }
        return node.physics.getValue();
    }

    /**
     * Creates a node, making room first: at the ceiling the least recently touched nodes are evicted
     * and the incoming request is always admitted. Eviction is deterministic — oldest last-touch
     * time first, then the older step, then the key's own ordering — so two runs of the same script
     * evict the same nodes.
     */
    private Node admit(Key key, float input, float a, float b, float c) {
        Node node = new Node(create(key.kind(), input, a, b, c), this.step, this.time);
        if (this.nodes.size() >= MAX_NODES) {
            makeRoom(key);
        }
        this.nodes.put(key, node);
        return node;
    }

    private void makeRoom(Key incoming) {
        List<String> samples = new ArrayList<>(CAPACITY_WARNING_SAMPLES);
        int evicted = 0;
        while (this.nodes.size() >= MAX_NODES) {
            Key victim = oldestKey();
            if (victim == null) {
                return;
            }
            this.nodes.remove(victim);
            evicted++;
            if (samples.size() < CAPACITY_WARNING_SAMPLES) {
                samples.add(victim.describe());
            }
        }
        if (!this.capacityWarningEmitted) {
            this.capacityWarningEmitted = true;
            this.logger.warn("[SM-PHYS] Node capacity {} reached: evicted {} least recently touched node(s) {} to admit {}",
                    MAX_NODES, evicted, samples, incoming.describe());
        }
    }

    private Key oldestKey() {
        Key victim = null;
        Node victimNode = null;
        for (var entry : this.nodes.entrySet()) {
            Node candidate = entry.getValue();
            if (victimNode == null || older(candidate, entry.getKey(), victimNode, victim)) {
                victim = entry.getKey();
                victimNode = candidate;
            }
        }
        return victim;
    }

    private static boolean older(Node candidate, Key candidateKey, Node incumbent, Key incumbentKey) {
        if (candidate.time != incumbent.time) {
            return candidate.time < incumbent.time;
        }
        if (candidate.step != incumbent.step) {
            return candidate.step < incumbent.step;
        }
        return candidateKey.compareTo(incumbentKey) < 0;
    }

    private static Filter create(Kind kind, float input, float a, float b, float c) {
        return kind == Kind.FIRST ? new FirstOrder(input, a) : new SecondOrder(input, a, b, c);
    }

    /** Pushes the bone scope second-order nodes are keyed by. */
    public void pushScope(int scope) {
        this.scopes.push(scope);
    }

    /** Pops the current bone scope; an empty stack means "no scope" and keys as {@code null}. */
    public void popScope() {
        if (!this.scopes.isEmpty()) {
            this.scopes.pop();
        }
    }

    /** Current bone scope, or {@code null} when no scope was pushed. */
    public Integer currentScope() {
        return this.scopes.peek();
    }

    /** Retires every node and bumps the generation; replacement filters start at their input. */
    public void clear() {
        this.initialized = false;
        this.time = 0;
        this.step = 0;
        this.generation++;
        this.recovery = false;
        this.capacityWarningEmitted = false;
        this.nodes.clear();
    }

    /** True once this generation has reported its capacity eviction. */
    public boolean capacityWarningEmitted() {
        return this.capacityWarningEmitted;
    }

    public boolean recovery() {
        return this.recovery;
    }

    public long step() {
        return this.step;
    }

    public double time() {
        return this.time;
    }

    public long generation() {
        return this.generation;
    }

    public int nodeCount() {
        return this.nodes.size();
    }

    /** A filter the graph advances; arguments are always {@code (input, a, b, c)} in graph form. */
    public interface Filter {
        void setArgs(float input, float a, float b, float c);

        void update(float timeStep);

        float getValue();
    }

    /**
     * First-order follower: {@code y' = (x - y) / response}.
     *
     * <p>The plain form clamps the step to the response, so a large frame gap cannot overshoot into
     * oscillation; the analytic form ({@code analytic = true}) integrates the exact exponential and
     * is what long-tail hair and tail noise use.
     */
    public static final class FirstOrder implements Filter {
        private float input;
        private float response;
        private float lastSimulation;
        private final boolean analytic;
        private double preciseValue;

        public FirstOrder(float input, float response) {
            this(input, response, false);
        }

        public FirstOrder(float input, float response, boolean analytic) {
            this.analytic = analytic;
            this.input = input;
            this.response = response;
            this.lastSimulation = finiteOrZero(input);
            this.preciseValue = this.lastSimulation;
        }

        @Override
        public void update(float timeStep) {
            if (!Float.isFinite(this.input) || !Float.isFinite(this.response)
                    || !Float.isFinite(timeStep) || timeStep <= 0.0f) {
                return;
            }
            float current = this.input;
            float constraints = finiteOrZero(this.response);
            if (constraints <= 0.0f) {
                this.lastSimulation = current;
                this.preciseValue = current;
                return;
            }
            if (this.analytic) {
                double next = this.preciseValue
                        + -Math.expm1(-(double) timeStep / constraints) * ((double) current - this.preciseValue);
                if (Float.isFinite((float) next)) {
                    this.preciseValue = next;
                    this.lastSimulation = (float) next;
                }
                return;
            }
            // Clamp the step to the response: a seek after an off-screen gap would otherwise make
            // (1 - step/response) negative and turn the follower into an oscillator.
            float step = Math.min(timeStep, constraints);
            this.lastSimulation = ((1 - (step / constraints)) * this.lastSimulation) + ((step / constraints) * current);
        }

        private static float finiteOrZero(float value) {
            return Float.isFinite(value) ? value : 0.0f;
        }

        @Override
        public void setArgs(float input, float a, float b, float c) {
            this.input = input;
            this.response = a;
        }

        @Override
        public float getValue() {
            return this.lastSimulation;
        }
    }

    /**
     * Second-order spring in the {@code (frequency, damping, response)} parameterisation.
     *
     * <p>{@code coefficient} is the damping ratio {@code z}, {@code response} the extra input
     * velocity gain. The plain form substeps the symplectic Euler update so the frequency bound
     * holds; the analytic form solves the driven oscillator exactly for a linear input ramp.
     */
    public static final class SecondOrder implements Filter {
        private static final float MIN_FREQUENCY = 0.001f;
        private static final float MAX_TIME_STEP = 0.1f;
        private static final int MAX_CYCLES = 16;
        private static final float PI = (float) Math.PI;

        private float inputFunction;
        private float lastSimulation;
        private float lastSimulationDot;
        private float input;
        private float frequency;
        private float coefficient;
        private float response;
        private final boolean analytic;
        private double preciseValue;
        private double preciseVelocity;

        public SecondOrder(float input, float frequency, float coefficient, float response) {
            this(input, frequency, coefficient, response, false);
        }

        public SecondOrder(float input, float frequency, float coefficient, float response, boolean analytic) {
            this.analytic = analytic;
            this.input = input;
            this.frequency = frequency;
            this.coefficient = coefficient;
            this.response = response;
            snapToInput(finiteOrZero(input));
        }

        @Override
        public void update(float timeStep) {
            if (!Float.isFinite(this.input) || !Float.isFinite(this.frequency)
                    || !Float.isFinite(this.coefficient) || !Float.isFinite(this.response)) {
                return;
            }
            float current = this.input;
            if (!Float.isFinite(timeStep) || timeStep <= 0.0f) {
                return;
            }
            if (this.analytic) {
                updateAnalytic(timeStep);
                return;
            }

            timeStep = Math.min(timeStep, MAX_TIME_STEP);
            float omega = clamp(finiteOrZero(this.frequency), MIN_FREQUENCY, 5.0f);
            float damping = clamp(finiteOrZero(this.coefficient), 0.0f, 1.0f);
            float gain = finiteOrZero(this.response);

            float k1 = damping / PI / omega;
            float k2 = 1.0f / (2.0f * PI * omega) / (2.0f * PI * omega);
            float k3 = gain * damping / 2.0f / PI / omega;
            if (!Float.isFinite(k1) || !Float.isFinite(k2) || k2 <= 0.0f || !Float.isFinite(k3)) {
                snapToInput(current);
                return;
            }

            float inputFunctionDot = (current - this.inputFunction) / timeStep;
            if (!Float.isFinite(inputFunctionDot)) {
                inputFunctionDot = 0.0f;
            }
            this.inputFunction = current;

            float maxTimeStep = (float) Math.sqrt(4.0f * k2 + k1 * k1) - k1;
            if (!Float.isFinite(maxTimeStep) || maxTimeStep <= 0.0f) {
                maxTimeStep = timeStep;
            }
            int cycleTime = clamp((int) Math.ceil(timeStep / maxTimeStep), 1, MAX_CYCLES);
            timeStep = timeStep / cycleTime;

            float dot = Float.isFinite(this.lastSimulationDot) ? this.lastSimulationDot : 0.0f;
            float simulation = Float.isFinite(this.lastSimulation) ? this.lastSimulation : current;
            for (; cycleTime > 0; cycleTime--) {
                simulation = simulation + timeStep * dot;
                dot = dot + timeStep * (k3 * inputFunctionDot + current - simulation - k1 * dot) / k2;
                if (!Float.isFinite(simulation) || !Float.isFinite(dot)) {
                    snapToInput(current);
                    return;
                }
            }
            this.lastSimulation = simulation;
            this.lastSimulationDot = dot;
        }

        private void snapToInput(float target) {
            this.inputFunction = target;
            this.lastSimulation = target;
            this.lastSimulationDot = 0.0f;
            this.preciseValue = target;
            this.preciseVelocity = 0;
        }

        /** Exact linear-ramp forcing for {@code y'' + 2 z w y' + w w y = w w x + r z w x'}. */
        private void updateAnalytic(double dt) {
            if (!Float.isFinite(this.frequency) || !Float.isFinite(this.coefficient)
                    || !Float.isFinite(this.response)) {
                return;
            }
            if (this.frequency <= 0) {
                snapToInput(this.input);
                return;
            }
            if (this.coefficient < 0) {
                return;
            }
            double w = 2 * Math.PI * this.frequency;
            double a = this.coefficient * w;
            double b = w * w;
            double velocity = ((double) this.input - this.inputFunction) / dt;
            double offset = (this.response - 2.0) * this.coefficient / w * velocity;
            double u = this.preciseValue - this.inputFunction - offset;
            double v = this.preciseVelocity - velocity;
            double nextU;
            double nextV;
            if (this.coefficient < 1) {
                double wd = w * Math.sqrt(1.0 - (double) this.coefficient * this.coefficient);
                double e = Math.exp(-a * dt);
                double c = Math.cos(wd * dt);
                double s = Math.sin(wd * dt) / wd;
                nextU = e * (u * c + (v + a * u) * s);
                nextV = e * (v * c - (a * v + b * u) * s);
            } else if (this.coefficient == 1) {
                double e = Math.exp(-a * dt);
                double c = v + a * u;
                nextU = e * (u + c * dt);
                nextV = e * (v - a * c * dt);
            } else {
                double d = Math.sqrt(a * a - b);
                double slow = -b / (a + d);
                double fast = -a - d;
                double c = (v - fast * u) / (slow - fast);
                double slowTerm = c * Math.exp(slow * dt);
                double fastTerm = (u - c) * Math.exp(fast * dt);
                nextU = slowTerm + fastTerm;
                nextV = slow * slowTerm + fast * fastTerm;
            }
            double y = this.input + offset + nextU;
            double yd = velocity + nextV;
            if (Float.isFinite((float) y) && Float.isFinite((float) yd)) {
                this.preciseValue = y;
                this.preciseVelocity = yd;
                this.lastSimulation = (float) y;
                this.lastSimulationDot = (float) yd;
                this.inputFunction = this.input;
            }
        }

        private static float finiteOrZero(float value) {
            return Float.isFinite(value) ? value : 0.0f;
        }

        @Override
        public void setArgs(float input, float a, float b, float c) {
            this.input = input;
            this.frequency = a;
            this.coefficient = b;
            this.response = c;
        }

        @Override
        public float getValue() {
            return this.lastSimulation;
        }
    }

    private static float clamp(float value, float minimum, float maximum) {
        if (value < minimum) {
            return minimum;
        }
        return value > maximum ? maximum : value;
    }

    private static int clamp(int value, int minimum, int maximum) {
        if (value < minimum) {
            return minimum;
        }
        return value > maximum ? maximum : value;
    }
}
