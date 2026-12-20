package dev.spm.core.scene.program;

import dev.spm.core.scene.MolangBindings.Call;
import dev.spm.core.scene.MolangValue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.spm.core.scene.CodedLoopMode;
import dev.spm.core.scene.MolangProgram;
import dev.spm.core.scene.program.ProgramControllerInput.BlendWeight;
import dev.spm.core.scene.program.ProgramControllerInput.StateInput;
import dev.spm.core.scene.program.ProgramControllerInput.Transition;

/**
 * Fail-closed static analyzer over Molang sources; it never evaluates a model expression.
 *
 * <p>Migrated from the host analyzer with its proof rules unchanged, so a model accepted by the host
 * is accepted here and a model the host rejected keeps the same reasons. The rules, in order:
 *
 * <ul>
 *   <li>only {@code v.}/{@code variable.} scalars are writable, only whole-step overwrites count;</li>
 *   <li>only known queries/inputs are readable, and an input read must also be written by the same
 *       program (otherwise no history protocol exists);</li>
 *   <li>only pure math, known random math and known query/log calls are legal effects;</li>
 *   <li>every output must be assigned on every path (short-circuit and ternary paths intersect);</li>
 *   <li>the clip must be a fixed-period loop, activated by exactly one unconditional controller
 *       state whose weight is the constant 1;</li>
 *   <li>no other site may read, write or share a physics node with the program's state, and a
 *       consumer outside the owning clip needs a proven phase;</li>
 *   <li>the period must fit the eight-step client-tick budget and stay inside the solver's
 *       recovery window when the program owns physics nodes.</li>
 * </ul>
 *
 * <p>Two structural adaptations of the host implementation, both behaviour preserving: an
 * expression is classified as a timeline site by the clip's own {@code poseExpressions} multiset
 * instead of arithmetic on expression counts (the host derived the same range from
 * {@code size - timelineCount - blendWeight}), and the accepted plan is returned in a map instead of
 * being written back into the host clip spec.
 */
public final class AnimationProgramAnalyzer {

    /** Pure math functions the analyzer proves side-effect free. */
    public static final Set<String> PURE_MATH = Set.of(
            "floor", "round", "ceil", "trunc", "clamp", "max", "min",
            "abs", "exp", "ln", "sqrt", "mod", "pow", "sin", "cos", "acos", "asin", "atan", "atan2",
            "lerp", "lerprotate", "hermite_blend", "hermite", "min_angle", "sign");

    /** Random math: legal but makes a program's history unprovable when it feeds a physics node. */
    public static final Set<String> RANDOM_MATH = Set.of(
            "random", "random_integer", "die_roll", "die_roll_integer", "randomi", "roll", "rolli");

    /** Entity inputs whose history the runtime records at 20 Hz before the step runs. */
    public static final Set<String> INPUTS = Set.of(
            "is_on_ground", "is_in_water", "is_on_fire", "is_sprinting",
            "is_swimming", "is_spectator", "is_riding", "is_sneaking",
            "health", "max_health", "hurt_time");

    /** Every query the engine can answer; anything else is an unknown binding. */
    public static final Set<String> KNOWN_QUERIES = Set.of(
            "life_time", "anim_time", "delta_time", "all_animations_finished", "any_animation_finished",
            "is_on_ground", "is_in_water", "is_on_fire", "is_sprinting", "is_swimming",
            "is_spectator", "is_riding", "is_sneaking", "health", "max_health", "hurt_time",
            "ground_speed", "vertical_speed", "head_x_rotation", "head_y_rotation",
            "body_x_rotation", "body_y_rotation", "eye_target_x_rotation", "eye_target_y_rotation",
            "modified_distance_moved", "walk_distance", "has_rider", "is_first_person",
            "is_in_water_or_rain", "is_eating", "is_playing_dead", "is_sleeping",
            "is_using_item", "item_in_use_duration", "item_max_use_duration",
            "item_remaining_use_duration", "is_swinging", "swing_time", "attack_time",
            "equipment_count", "cape_flap_amount", "player_level", "is_jumping", "has_cape",
            "actor_count", "moon_phase", "time_of_day", "time_stamp", "yaw_speed",
            "cardinal_facing_2d", "distance_from_camera", "is_alive",
            "biome_has_all_tags", "biome_has_any_tag", "relative_block_has_all_tags",
            "relative_block_has_any_tag", "is_item_name_any", "equipped_item_all_tags",
            "equipped_item_any_tag", "position", "position_delta", "rotation_to_camera",
            "max_durability", "remaining_durability", "get_equipped_item_name");

    private AnimationProgramAnalyzer() {
    }

    /** What one expression does: its scalars, its physics nodes, its inputs and its unknowns. */
    public record Facts(
            Set<String> reads,
            Set<String> writes,
            Set<String> physicsNodes,
            Map<String, String> inputs,
            Map<String, String> times,
            List<String> reasons,
            boolean unknownEffect) {

        public Facts {
            reads = Set.copyOf(reads);
            writes = Set.copyOf(writes);
            physicsNodes = Set.copyOf(physicsNodes);
            inputs = Map.copyOf(inputs);
            times = Map.copyOf(times);
            reasons = List.copyOf(reasons);
        }
    }

    /** The analyzer's whole output: accepted plans by clip resource, plus every diagnostic. */
    public record Result(Map<String, AnimationProgramPlan> plans, List<AnimationProgramPlan.Diagnostic> diagnostics) {

        public Result {
            plans = Map.copyOf(plans);
            diagnostics = List.copyOf(diagnostics);
        }

        public long acceptedCount() {
            return this.diagnostics.stream().filter(AnimationProgramPlan.Diagnostic::accepted).count();
        }
    }

    private static final class Scan {
        final Set<String> reads = new LinkedHashSet<>();
        final Set<String> writes = new LinkedHashSet<>();
        final Set<String> nodes = new LinkedHashSet<>();
        final Map<String, String> inputs = new LinkedHashMap<>();
        final Map<String, String> times = new LinkedHashMap<>();
        final List<String> reasons = new ArrayList<>();
        boolean unknown;

        void reject(String reason) {
            if (!this.reasons.contains(reason)) {
                this.reasons.add(reason);
            }
        }

        Facts result() {
            return new Facts(this.reads, this.writes, this.nodes, this.inputs, this.times, this.reasons, this.unknown);
        }
    }

    private record Site(
            String resource,
            int clipIndex,
            boolean timeline,
            boolean control,
            ProgramScript value,
            Facts facts,
            String unknownReason) {
        Site(String resource, int clipIndex, boolean timeline, boolean control, ProgramScript value, Facts facts) {
            this(resource, clipIndex, timeline, control, value, facts, facts.unknownEffect()
                    ? resource + ": unknown effects prevent proving ownership" : null);
        }
    }

    /** Inspects one expression source; {@code null} is an unknown binding, not a constant zero. */
    public static Facts inspect(String source) {
        return inspect(source == null ? null : ProgramScript.compile(source));
    }

    private static Facts inspect(ProgramScript script) {
        return analyze(script, null, null);
    }

    /** Immutable script summary. Scope is supplied by the consumer at binding time. */
    public record Analysis(Facts facts, List<Call> calls) {
        public Analysis {
            calls = List.copyOf(calls);
        }

        public List<Call> literalCalls(String scope) {
            if (scope == null || scope.isEmpty()) return calls;
            try {
                return calls.stream().map(c -> new Call(c.name(), c.arguments(), c.occurrence(), scope)).toList();
            } catch (IllegalArgumentException invalidScope) {
                return List.of();
            }
        }
    }

    public static Analysis analyze(String source) {
        Set<Call> calls = new LinkedHashSet<>();
        Facts facts = analyze(source == null ? null : ProgramScript.compile(source), calls, null);
        return new Analysis(facts, List.copyOf(calls));
    }

    private static Facts analyze(ProgramScript script, Set<Call> calls, List<Expr> tree) {
        Scan scan = new Scan();
        if (script == null) {
            scan.unknown = true;
            scan.reject("unknown value binding");
            return scan.result();
        }
        if (!script.parsedSuccessfully()) {
            scan.unknown = true;
            String fail = script.failure();
            scan.reject("parse failure: " + (fail == null ? "invalid expression" : fail));
            return scan.result();
        }
        if (script.isConstant()) {
            return scan.result();
        }
        try {
            List<Expr> ast = new ExprParser(script.source(), calls).parseProgram();
            if (tree != null) tree.addAll(ast);
            for (Expr expr : ast) {
                walk(expr, scan, false);
            }
        } catch (RuntimeException parseEx) {
            scan.unknown = true;
            if (calls != null) calls.clear();
            scan.reject("parse failure: " + parseEx.getMessage());
        }
        return scan.result();
    }

    private static final Set<String> CORE_NATIVE_CALLS = Set.of(
            "ysm.first_order", "ysm.second_order", "ysm.perlin_noise",
            "ysm.play_sound", "ysm.stop_sound", "ysm.stop_all_sounds", "ysm.sync", "ysm.defer",
            "ysm.bone_color", "ysm.bone_transparency", "ysm.bone_glow",
            "ysm.particle", "ysm.abs_particle",
            "ctrl.set_animation", "ctrl.set_beginning_transition_length", "ctrl.set_animation_speed",
            "ctrl.reset", "ctrl.reset_animation", "ctrl.stop_transition", "ctrl.indicate_reload");

    private static List<MolangValue> literalArguments(List<Expr> args) {
        List<MolangValue> values = new ArrayList<>(args.size());
        for (Expr arg : args) {
            if (!(arg instanceof LiteralExpr literal)) {
                return null;
            }
            if (literal.stringValue() != null) {
                values.add(MolangValue.text(literal.stringValue()));
            } else if (literal.numberValue() != null) {
                values.add(MolangValue.number(literal.numberValue()));
            } else {
                return null;
            }
        }
        return List.copyOf(values);
    }

    /**
     * Whole-step overwrite proof for one source: a scalar in {@code state} that is read before it is
     * assigned makes the accumulator's recovery unprovable.
     */
    static List<String> definiteOverwrites(String source, Set<String> state) {
        List<String> reasons = new ArrayList<>();
        ProgramScript script = ProgramScript.compile(source);
        if (script == null || !script.parsedSuccessfully() || script.isConstant()) {
            return reasons;
        }
        Set<String> assigned = new HashSet<>();
        try {
            List<Expr> ast = new ExprParser(script.source()).parseProgram();
            Proof.of(ast).apply(assigned, state, reasons);
            if (!assigned.containsAll(state)) {
                reasons.add("outputs not overwritten on every step");
            }
        } catch (RuntimeException ignored) {
            reasons.add("outputs not overwritten on every step");
        }
        return reasons;
    }

    /** Analyzes a whole model and returns the accepted plans plus every diagnostic. */
    public static Result bind(ProgramModelInput model, String modelId) {
        return bind(model, modelId, ProgramLogger.noop());
    }

    /** Analyzes a whole model, reporting each clip's decision through {@code logger}. */
    public static Result bind(ProgramModelInput model, String modelId, ProgramLogger logger) {
        return bind(model, modelId, logger, new Binding());
    }

    /** Per-assembly script table. Structural trees never escape the script scan.
     * Registered keys stand in for source strings in model inputs and may distinguish
     * different compilation outcomes for identical text. Never share across threads. */
    public static final class Binding {
        private final Map<String, ProgramScript> scripts = new HashMap<>();
        private final Map<ProgramScript, Analysis> summaries = new HashMap<>();
        private final Map<ProgramScript, Proof> proofs = new HashMap<>();

        public void register(String key, String source, MolangProgram program, String failure,
                             boolean constant, double value) {
            Objects.requireNonNull(source);
            if (failure == null && !constant) Objects.requireNonNull(program);
            if (scripts.putIfAbsent(Objects.requireNonNull(key),
                    new ProgramScript(source, failure, program, constant, value)) != null)
                throw new IllegalArgumentException("Duplicate script key");
        }

        private record Range(int start, int end) {}
        private final Map<ProgramClipInput, Range> ranges = new java.util.IdentityHashMap<>();

        /** Explicit half-open timeline interval for mapped clips, independent of text equality. */
        public void timeline(ProgramClipInput clip, int start, int end) {
            Objects.checkFromToIndex(start, end, clip.allExpressions().size());
            ranges.put(clip, new Range(start, end));
        }

        private ProgramScript resolve(String key) {
            return scripts.computeIfAbsent(key, ProgramScript::compile);
        }

        public Analysis summary(String key) {
            return summary(resolve(key));
        }

        private Analysis summary(ProgramScript script) {
            return summaries.computeIfAbsent(script, value -> {
                List<Expr> tree = new ArrayList<>();
                Set<Call> calls = new LinkedHashSet<>();
                Facts facts = analyze(value, calls, tree);
                proofs.put(value, Proof.of(tree));
                return new Analysis(facts, List.copyOf(calls));
            });
        }

        private Proof proof(ProgramScript script) {
            summary(script);
            return proofs.get(script);
        }
    }

    public static Result bind(ProgramModelInput model, String modelId, ProgramLogger logger, Binding binding) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(logger, "logger");
        List<Site> sites = new ArrayList<>();
        Intersections intersections = new Intersections();
        List<ProgramClipInput> clips = model.clips();
        for (int clipIndex = 0; clipIndex < clips.size(); clipIndex++) {
            ProgramClipInput clip = clips.get(clipIndex);
            Binding.Range range = binding.ranges.get(clip);
            Map<String, Integer> nonTimeline = range == null ? multiset(clip.poseExpressions()) : Map.of();
            int index = 0;
            for (String expression : clip.allExpressions()) {
                boolean timeline = range == null ? !consume(nonTimeline, expression)
                        : index >= range.start() && index < range.end();
                ProgramScript script = binding.resolve(expression);
                sites.add(new Site(clip.resource() + "/expression/" + index++, clipIndex, timeline, false,
                        script, binding.summary(script).facts()));
            }
        }
        List<ProgramControllerInput> controllers = model.controllers();
        int index = 0;
        for (ProgramControllerInput controller : controllers) {
            for (StateInput state : controller.states()) {
                List<ProgramScript> values = new ArrayList<>();
                for (String source : state.onEntry()) {
                    values.add(binding.resolve(source));
                }
                for (String source : state.onExit()) {
                    values.add(binding.resolve(source));
                }
                for (BlendWeight pair : state.blendWeights()) {
                    if (pair.weight() != null) {
                        values.add(binding.resolve(pair.weight()));
                    }
                }
                for (Transition pair : state.transitions()) {
                    if (pair.condition() != null) {
                        values.add(binding.resolve(pair.condition()));
                    }
                }
                for (ProgramScript value : values) {
                    sites.add(new Site("controller/" + index++ + "/" + state.name(), -1, false, true, value,
                            binding.summary(value).facts()));
                }
            }
        }
        model.functions().forEach((name, source) -> {
            ProgramScript script = binding.resolve(source);
            sites.add(new Site("functions/" + name, -1, false, true, script, binding.summary(script).facts()));
        });
        for (String source : model.externalControls()) {
            ProgramScript script = binding.resolve(source);
            sites.add(new Site("gui/" + index++, -1, false, true, script, binding.summary(script).facts()));
        }

        List<AnimationProgramPlan.Diagnostic> diagnostics = new ArrayList<>();
        Map<String, AnimationProgramPlan> plans = new LinkedHashMap<>();
        for (int clipIndex = 0; clipIndex < clips.size(); clipIndex++) {
            ProgramClipInput clip = clips.get(clipIndex);
            if (!clip.hasTimelineStatements() || clip.stableAttachmentGraph()) {
                continue;
            }
            List<ProgramScript> statements = new ArrayList<>();
            for (String line : clip.timelineStatements()) {
                statements.add(binding.resolve(line));
            }
            Scan merged = new Scan();
            for (ProgramScript statement : statements) {
                merge(merged, binding.summary(statement).facts());
            }
            List<String> reasons = new ArrayList<>(merged.reasons);
            double period = clip.lengthSeconds();
            if (clip.loopMode() != CodedLoopMode.LOOP || !Double.isFinite(period) || period <= 0) {
                reasons.add("not a fixed periodic timeline");
            }
            if (clip.hasNonZeroEventTime()) {
                reasons.add("timeline has nonzero event times");
            }
            if (clip.hasSoundEffects()) {
                reasons.add("mixed events");
            }
            if (merged.writes.isEmpty()) {
                reasons.add("no persistent scalar outputs");
            }
            if (Double.isFinite(period) && period < .05 / 8) {
                reasons.add("period exceeds the eight-step client-tick budget");
            }
            if (!merged.nodes.isEmpty() && period > AdaptivePhysicsGraph.RECOVERY_SECONDS) {
                reasons.add("physics period exceeds the existing solver recovery window");
            }
            Set<String> assigned = new HashSet<>();
            for (ProgramScript statement : statements) {
                if (!statement.parsedSuccessfully()) {
                    continue;
                }
                binding.proof(statement).apply(assigned, merged.writes, reasons);
            }
            if (!assigned.containsAll(merged.writes)) {
                reasons.add("outputs not overwritten on every step");
            }
            if (!merged.writes.containsAll(merged.reads)) {
                reasons.add("external scalar input/writer has no history protocol");
            }

            int references = 0;
            boolean staticActivation = true;
            for (ProgramControllerInput controller : controllers) {
                String initialState = controller.initialState();
                for (StateInput state : controller.states()) {
                    for (BlendWeight pair : state.blendWeights()) {
                        if (pair.animationName().equals(clip.animationName())) {
                            references++;
                            staticActivation &= controller.states().size() == 1
                                    && initialState.equals(state.name())
                                    && state.transitions().isEmpty()
                                    && state.onEntry().isEmpty()
                                    && state.onExit().isEmpty()
                                    && !"builtin".equals(state.name())
                                    && constantOne(pair.weight(), binding);
                        }
                    }
                }
            }
            if (references != 1 || !staticActivation) {
                reasons.add("activation/phase is not a single unconditional controller state");
            }

            List<ProgramScript> poses = new ArrayList<>();
            for (Site site : sites) {
                if (site.clipIndex() == clipIndex && site.timeline()) continue;
                boolean dependent = intersections.intersects(merged.writes, site.facts().reads())
                        || intersections.intersects(merged.writes, site.facts().writes())
                        || intersections.intersects(merged.nodes, site.facts().physicsNodes());
                if (site.facts().unknownEffect()) {
                    reasons.add(site.unknownReason());
                }
                if (!dependent) {
                    continue;
                }
                if (!site.control() && site.clipIndex() != clipIndex) {
                    reasons.add(site.resource() + ": consumer phase outside the owning clip is not proven");
                }
                if (site.control() || !site.facts().writes().isEmpty() || !site.facts().physicsNodes().isEmpty()) {
                    reasons.add(site.resource() + ": shared writer/physics node or controller feedback");
                } else {
                    reasons.addAll(site.facts().reasons());
                    if (!site.facts().inputs().isEmpty() || !site.facts().times().isEmpty()
                            || !merged.writes.containsAll(site.facts().reads())) {
                        reasons.add(site.resource() + ": consumer has an independent input/time domain");
                    }
                    poses.add(site.value());
                }
            }
            // Compact in place, preserving first occurrence and diagnostic order.
            Set<String> seen = new HashSet<>(reasons.size());
            reasons.removeIf(reason -> !seen.add(reason));
            var diagnostic = new AnimationProgramPlan.Diagnostic(
                    clip.resource(), period, merged.reads, merged.writes,
                    merged.nodes, AnimationProgramPlan.Phase.TIMELINE_START, reasons);
            diagnostics.add(diagnostic);
            if (diagnostic.accepted()) {
                plans.put(clip.resource(), new AnimationProgramPlan(
                        clip.resource(), clip.animationName(), period, programs(statements),
                        merged.reads, merged.writes, merged.nodes, merged.inputs, merged.times,
                        programs(poses),
                        AnimationProgramPlan.Phase.TIMELINE_START, AnimationProgramPlan.Recovery.REBUILD_PHYSICS_AND_OVERWRITE));
            }
            logger.info(
                    "[SM-PROGRAM] model={} program={} period={} phase={} reads={} writes={} nodes={} accepted={} reasons={}",
                    modelId, clip.resource(), period, diagnostic.phase(), merged.reads, merged.writes,
                    merged.nodes, diagnostic.accepted(), reasons.stream().limit(8).toList());
        }
        return new Result(plans, diagnostics);
    }

    private static List<MolangProgram> programs(List<ProgramScript> scripts) {
        List<MolangProgram> result = new ArrayList<>(scripts.size());
        for (ProgramScript script : scripts) {
            MolangProgram program = script.program();
            if (program == null && script.isConstant()) program = MolangProgram.constant(script.constantValue());
            if (program == null) {
                throw new IllegalStateException("Accepted program contains an unparsed expression");
            }
            result.add(program);
        }
        return result;
    }

    private static Map<String, Integer> multiset(List<String> values) {
        Map<String, Integer> counts = new HashMap<>();
        for (String value : values) {
            counts.merge(value, 1, Integer::sum);
        }
        return counts;
    }

    private static boolean consume(Map<String, Integer> counts, String value) {
        Integer remaining = counts.get(value);
        if (remaining == null || remaining <= 0) {
            return false;
        }
        counts.put(value, remaining - 1);
        return true;
    }

    private static void walk(Expr expr, Scan scan, boolean writing) {
        if (expr instanceof LiteralExpr) {
            return;
        }
        if (expr instanceof ReturnExpr ret) {
            walk(ret.value(), scan, false);
            return;
        }
        if (expr instanceof ThisExpr) {
            scan.reject("unsupported expression: ThisExpression");
            return;
        }
        if (expr instanceof ArrowExpr arrow) {
            scan.unknown = true;
            scan.reject("foreign context");
            walk(arrow.left(), scan, false);
            walk(arrow.right(), scan, false);
            return;
        }
        if (expr instanceof VarExpr varExpr) {
            String lower = varExpr.symbol().toLowerCase(Locale.ROOT);
            String scopedName = scopedVarName(lower);
            if (scopedName != null) {
                (writing ? scan.writes : scan.reads).add(scopedName);
            } else if (lower.startsWith("q.") || lower.startsWith("query.")) {
                String qName = lower.substring(lower.indexOf('.') + 1);
                if (qName.equals("life_time") || qName.equals("anim_time")) {
                    scan.times.put(qName, qName);
                } else if (INPUTS.contains(qName)) {
                    scan.inputs.put(qName, qName);
                } else if (KNOWN_QUERIES.contains(qName)) {
                    scan.reject("input history unavailable: query." + qName);
                } else {
                    scan.unknown = true;
                    scan.reject("unknown input binding: " + (lower.startsWith("q.") ? "query." + qName : lower));
                }
            } else if (lower.startsWith("v.") || lower.startsWith("variable.")) {
                scan.reject("unsupported variable scope: " + varExpr.symbol());
                if (writing) {
                    scan.unknown = true;
                }
            } else {
                scan.unknown = true;
                scan.reject("unknown input binding: " + lower);
            }
            return;
        }
        if (expr instanceof AssignExpr assign) {
            walk(assign.right(), scan, false);
            if (assign.left() instanceof VarExpr v && scopedVarName(v.symbol().toLowerCase(Locale.ROOT)) != null) {
                walk(v, scan, true);
            } else {
                scan.unknown = true;
                scan.reject("dynamic or structured write");
            }
            return;
        }
        if (expr instanceof BinaryExpr binary) {
            walk(binary.left(), scan, false);
            walk(binary.right(), scan, false);
            return;
        }
        if (expr instanceof PropertyExpr property) {
            // Preserve dependencies even when the scalar optimizer cannot prove the field type.
            walk(property.owner(), scan, false);
            scan.reject("unsupported property access");
            return;
        }
        if (expr instanceof UnaryExpr unary) {
            walk(unary.expr(), scan, false);
            return;
        }
        if (expr instanceof TernaryExpr ternary) {
            walk(ternary.cond(), scan, false);
            walk(ternary.whenTrue(), scan, false);
            if (ternary.whenFalse() != null) {
                walk(ternary.whenFalse(), scan, false);
            }
            return;
        }
        if (expr instanceof BlockExpr block) {
            for (Expr child : block.statements()) {
                walk(child, scan, false);
            }
            return;
        }
        if (expr instanceof CallExpr call) {
            String symbol = call.symbol().toLowerCase(Locale.ROOT);
            boolean math = symbol.startsWith("math.") && PURE_MATH.contains(symbol.substring(5));
            boolean first = "ysm.first_order".equals(symbol);
            boolean second = "ysm.second_order".equals(symbol);
            if (first || second) {
                if (call.args().isEmpty() || !(call.args().get(0) instanceof LiteralExpr lit)
                        || lit.stringValue() == null || lit.stringValue().isEmpty()) {
                    scan.reject("dynamic physics identity");
                } else {
                    scan.nodes.add((first ? "first:" : "second:timeline:") + lit.stringValue());
                }
            } else if (!math) {
                boolean knownRandom = symbol.startsWith("math.") && RANDOM_MATH.contains(symbol.substring(5));
                boolean knownQuery = (symbol.startsWith("query.") || symbol.startsWith("q."))
                        && KNOWN_QUERIES.contains(symbol.substring(symbol.indexOf('.') + 1));
                scan.unknown |= !knownRandom && !knownQuery;
                scan.reject("unsupported call effect: " + symbol);
            }
            for (Expr arg : call.args()) {
                walk(arg, scan, false);
            }
        }
    }

    /** Ordered reads before a guaranteed write, plus unconditional outputs.
     * A null entry denotes an early return at its original diagnostic position.
     * Only these facts cross statement boundaries, never Expr nodes. */
    private record Proof(Set<String> writes, Set<String> required, boolean one) {
        static Proof of(List<Expr> tree) {
            Set<String> writes = new HashSet<>();
            Set<String> required = new LinkedHashSet<>();
            for (Expr expr : tree) definite(expr, writes, required);
            boolean one = tree.size() == 1 && tree.get(0) instanceof LiteralExpr lit
                    && lit.numberValue() != null && lit.numberValue() == 1.0;
            return new Proof(writes.isEmpty() ? Set.of() : writes, required.isEmpty() ? Set.of() : required, one);
        }

        void apply(Set<String> assigned, Set<String> state, List<String> reasons) {
            for (String name : required) {
                if (name == null) reasons.add("early return in state program");
                else if (state.contains(name) && !assigned.contains(name))
                    reasons.add("unverified history/accumulator recovery: " + name);
            }
            assigned.addAll(writes);
        }
    }

    private static void definite(Expr expr, Set<String> assigned, Set<String> required) {
        if (expr instanceof LiteralExpr || expr instanceof ThisExpr) {
            return;
        }
        if (expr instanceof ReturnExpr ret) {
            required.add(null);
            definite(ret.value(), assigned, required);
            return;
        }
        if (expr instanceof VarExpr varExpr) {
            String name = scopedVarName(varExpr.symbol().toLowerCase(Locale.ROOT));
            if (name != null && !assigned.contains(name)) {
                required.add(name);
            }
            return;
        }
        if (expr instanceof AssignExpr assign) {
            definite(assign.right(), assigned, required);
            if (assign.left() instanceof VarExpr varExpr) {
                String name = scopedVarName(varExpr.symbol().toLowerCase(Locale.ROOT));
                if (name != null) {
                    assigned.add(name);
                }
            }
            return;
        }
        if (expr instanceof BinaryExpr binary) {
            definite(binary.left(), assigned, required);
            // Only conditional RHS writes need isolation.
            definite(binary.right(), binary.shortCircuit() ? new HashSet<>(assigned) : assigned, required);
            return;
        }
        if (expr instanceof PropertyExpr property) {
            definite(property.owner(), assigned, required);
            return;
        }
        if (expr instanceof UnaryExpr unary) {
            definite(unary.expr(), assigned, required);
            return;
        }
        if (expr instanceof BlockExpr block) {
            for (Expr child : block.statements()) {
                definite(child, assigned, required);
            }
            return;
        }
        if (expr instanceof ArrowExpr arrow) {
            definite(arrow.left(), assigned, required);
            definite(arrow.right(), assigned, required);
            return;
        }
        if (expr instanceof TernaryExpr ternary) {
            definite(ternary.cond(), assigned, required);
            Set<String> a = new HashSet<>(assigned);
            Set<String> b = new HashSet<>(assigned);
            definite(ternary.whenTrue(), a, required);
            if (ternary.whenFalse() != null) {
                definite(ternary.whenFalse(), b, required);
            }
            a.retainAll(b);
            assigned.addAll(a);
            return;
        }
        if (expr instanceof CallExpr call) {
            for (Expr arg : call.args()) {
                definite(arg, assigned, required);
            }
        }
    }

    private static String scopedVarName(String lowerSymbol) {
        if (lowerSymbol.startsWith("v.")) {
            String rest = lowerSymbol.substring(2);
            return rest.indexOf('.') >= 0 ? null : rest;
        }
        if (lowerSymbol.startsWith("variable.")) {
            String rest = lowerSymbol.substring(9);
            return rest.indexOf('.') >= 0 ? null : rest;
        }
        return null;
    }

    /** Used only after each scan has finished merging its symbols. The same immutable
     * site sets and completed clip sets are probed millions of times during binding.
     * Snapshot the smaller side once by identity, without hashing the set contents. */
    private static final class Intersections {
        private final Map<Set<String>, String[]> symbols = new java.util.IdentityHashMap<>();

        boolean intersects(Set<String> a, Set<String> b) {
            if (a.isEmpty() || b.isEmpty()) return false;
            Set<String> smaller = a.size() <= b.size() ? a : b;
            Set<String> larger = smaller == a ? b : a;
            String[] names = symbols.computeIfAbsent(smaller, set -> set.toArray(String[]::new));
            for (String name : names) {
                if (larger.contains(name)) return true;
            }
            return false;
        }
    }

    private static boolean constantOne(String source, Binding binding) {
        if (source == null) {
            return true;
        }
        ProgramScript value = binding.resolve(source);
        if (value.isConstant()) {
            return value.constantValue() == 1.0;
        }
        if (!value.parsedSuccessfully()) {
            return false;
        }
        return binding.proof(value).one();
    }

    private static void merge(Scan into, Facts facts) {
        into.reads.addAll(facts.reads());
        into.writes.addAll(facts.writes());
        into.nodes.addAll(facts.physicsNodes());
        into.inputs.putAll(facts.inputs());
        into.times.putAll(facts.times());
        into.reasons.addAll(facts.reasons());
        into.unknown |= facts.unknownEffect();
    }

    // ---- Lightweight AST parser for static proof checks ----

    private sealed interface Expr permits LiteralExpr, ThisExpr, VarExpr, AssignExpr, BinaryExpr, ArrowExpr,
            UnaryExpr, PropertyExpr, TernaryExpr, BlockExpr, CallExpr, ReturnExpr {
    }

    private record LiteralExpr(Double numberValue, String stringValue) implements Expr {
    }

    private record ThisExpr() implements Expr {
    }

    private record VarExpr(String symbol) implements Expr {
    }

    private record AssignExpr(Expr left, Expr right) implements Expr {
    }

    private record BinaryExpr(Expr left, Expr right, boolean shortCircuit) implements Expr {
    }

    private record ArrowExpr(Expr left, Expr right) implements Expr {
    }

    private record PropertyExpr(Expr owner) implements Expr {}

    private record UnaryExpr(Expr expr) implements Expr {
    }

    private record TernaryExpr(Expr cond, Expr whenTrue, Expr whenFalse) implements Expr {
    }

    private record BlockExpr(List<Expr> statements) implements Expr {
    }

    private record CallExpr(String symbol, List<Expr> args) implements Expr {
    }

    private record ReturnExpr(Expr value) implements Expr {
    }

    private static final class ExprParser {
        private final String s;
        private int pos;

        private final Set<Call> calls;

        ExprParser(String s) {
            this(s, null);
        }

        ExprParser(String s, Set<Call> calls) {
            this.calls = calls;
            this.s = s;
        }

        List<Expr> parseProgram() {
            List<Expr> list = new ArrayList<>();
            skipWs();
            while (this.pos < this.s.length()) {
                if (peek() == ';') {
                    this.pos++;
                    skipWs();
                    continue;
                }
                list.add(parseAssignment());
                skipWs();
                while (this.pos < this.s.length() && peek() == ';') {
                    this.pos++;
                    skipWs();
                }
            }
            return list;
        }

        private Expr parseAssignment() {
            Expr left = parseTernary();
            skipWs();
            if (peek() == '=' && peekAt(this.pos + 1) != '=') {
                this.pos++;
                return new AssignExpr(left, parseAssignment());
            }
            return left;
        }

        private Expr parseTernary() {
            Expr cond = parseCoalesce();
            skipWs();
            if (peek() == '?' && peekAt(this.pos + 1) != '?') {
                this.pos++;
                Expr whenTrue = parseAssignment();
                skipWs();
                Expr whenFalse = null;
                if (peek() == ':') {
                    this.pos++;
                    whenFalse = parseAssignment();
                }
                return new TernaryExpr(cond, whenTrue, whenFalse);
            }
            return cond;
        }

        private Expr parseCoalesce() {
            Expr left = parseOr();
            while (match("??")) {
                left = new BinaryExpr(left, parseOr(), true);
            }
            return left;
        }

        private Expr parseOr() {
            Expr left = parseAnd();
            while (match("||")) {
                left = new BinaryExpr(left, parseAnd(), true);
            }
            return left;
        }

        private Expr parseAnd() {
            Expr left = parseComparison();
            while (match("&&")) {
                left = new BinaryExpr(left, parseComparison(), true);
            }
            return left;
        }

        private Expr parseComparison() {
            Expr left = parseAdd();
            while (true) {
                skipWs();
                if (match("==") || match("!=") || match("<=") || match(">=")) {
                    left = new BinaryExpr(left, parseAdd(), false);
                } else if (peek() == '<' || peek() == '>') {
                    this.pos++;
                    left = new BinaryExpr(left, parseAdd(), false);
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseAdd() {
            Expr left = parseMul();
            while (true) {
                skipWs();
                if (match("->")) {
                    left = new ArrowExpr(left, parseMul());
                } else if (peek() == '+' || peek() == '-') {
                    this.pos++;
                    left = new BinaryExpr(left, parseMul(), false);
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseMul() {
            Expr left = parseUnary();
            while (true) {
                skipWs();
                char c = peek();
                if (c == '*' || c == '/') {
                    this.pos++;
                    left = new BinaryExpr(left, parseUnary(), false);
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseUnary() {
            skipWs();
            char c = peek();
            if (c == '!' || c == '-' || c == '+') {
                this.pos++;
                return new UnaryExpr(parseUnary());
            }
            Expr owner = parsePrimary();
            while (match(".")) {
                skipWs();
                if (!Character.isLetter(peek()) && peek() != '_')
                    throw new IllegalArgumentException("Expected property name");
                while (Character.isLetterOrDigit(peek()) || peek() == '_') this.pos++;
                owner = new PropertyExpr(owner);
            }
            return owner;
        }

        private Expr parsePrimary() {
            skipWs();
            if (this.pos >= this.s.length()) {
                return new LiteralExpr(0.0, null);
            }
            char c = peek();
            if (c == '(') {
                this.pos++;
                Expr inner = parseAssignment();
                skipWs();
                if (peek() == ')') {
                    this.pos++;
                }
                return inner;
            }
            if (c == '{') {
                this.pos++;
                List<Expr> stmts = new ArrayList<>();
                skipWs();
                while (this.pos < this.s.length() && peek() != '}') {
                    if (peek() == ';') {
                        this.pos++;
                        skipWs();
                        continue;
                    }
                    stmts.add(parseAssignment());
                    skipWs();
                    while (this.pos < this.s.length() && peek() == ';') {
                        this.pos++;
                        skipWs();
                    }
                }
                if (peek() == '}') {
                    this.pos++;
                }
                return new BlockExpr(stmts);
            }
            if (c == '\'' || c == '"') {
                char quote = c;
                this.pos++;
                StringBuilder sb = new StringBuilder();
                while (this.pos < this.s.length() && this.s.charAt(this.pos) != quote) {
                    if (this.s.charAt(this.pos) == '\\' && this.pos + 1 < this.s.length()) {
                        this.pos++;
                    }
                    sb.append(this.s.charAt(this.pos++));
                }
                if (this.pos < this.s.length()) {
                    this.pos++;
                }
                return new LiteralExpr(null, sb.toString());
            }
            if (Character.isDigit(c) || (c == '.' && Character.isDigit(peekAt(this.pos + 1)))) {
                int start = this.pos;
                while (this.pos < this.s.length() && (Character.isDigit(this.s.charAt(this.pos))
                        || this.s.charAt(this.pos) == '.' || this.s.charAt(this.pos) == 'e'
                        || this.s.charAt(this.pos) == 'E')) {
                    if ((this.s.charAt(this.pos) == 'e' || this.s.charAt(this.pos) == 'E')
                            && this.pos + 1 < this.s.length()
                            && (this.s.charAt(this.pos + 1) == '+' || this.s.charAt(this.pos + 1) == '-')) {
                        this.pos++;
                    }
                    this.pos++;
                }
                return new LiteralExpr(Double.parseDouble(this.s.substring(start, this.pos)), null);
            }
            int start = this.pos;
            while (this.pos < this.s.length() && (Character.isLetterOrDigit(this.s.charAt(this.pos))
                    || this.s.charAt(this.pos) == '_' || this.s.charAt(this.pos) == '.')) {
                this.pos++;
            }
            if (this.pos == start) {
                throw new IllegalArgumentException("Unexpected token '" + this.s.charAt(this.pos++) + "'");
            }
            String ident = this.s.substring(start, this.pos);
            String lower = ident.toLowerCase(Locale.ROOT);
            if ("return".equals(lower)) {
                return new ReturnExpr(parseAssignment());
            }
            if ("this".equals(lower)) {
                return new ThisExpr();
            }
            if ("true".equals(lower)) {
                return new LiteralExpr(1.0, null);
            }
            if ("false".equals(lower)) {
                return new LiteralExpr(0.0, null);
            }
            skipWs();
            if (peek() == '(') {
                this.pos++;
                List<Expr> args = new ArrayList<>();
                skipWs();
                if (peek() != ')') {
                    args.add(parseAssignment());
                    skipWs();
                    while (peek() == ',') {
                        this.pos++;
                        args.add(parseAssignment());
                        skipWs();
                    }
                }
                if (peek() == ')') {
                    this.pos++;
                }
                // A nested call makes its parent dynamic, so completed literal calls
                // occur in source order even when arguments contain other calls.
                if (calls != null && !CORE_NATIVE_CALLS.contains(lower)) {
                    try {
                        List<MolangValue> values = literalArguments(args);
                        // Call normalizes case and namespace aliases before deduplication.
                        if (values != null) calls.add(new Call(ident, values));
                    } catch (IllegalArgumentException invalidBinding) {
                        // Binding limits must never affect dependency analysis.
                    }
                }
                return new CallExpr(ident, args);
            }
            return new VarExpr(ident);
        }

        private void skipWs() {
            while (this.pos < this.s.length() && Character.isWhitespace(this.s.charAt(this.pos))) {
                this.pos++;
            }
        }

        private char peek() {
            return this.pos < this.s.length() ? this.s.charAt(this.pos) : '\0';
        }

        private char peekAt(int index) {
            return index < this.s.length() ? this.s.charAt(index) : '\0';
        }

        private boolean match(String token) {
            skipWs();
            if (this.s.startsWith(token, this.pos)) {
                this.pos += token.length();
                return true;
            }
            return false;
        }
    }
}
