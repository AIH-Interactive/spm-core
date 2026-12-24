package dev.spm.core.scene;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Private candidate state, copied before each scene frame and committed by its owner. */
final class ControllerRuntime<P> {
    record WeightedClip(AnimationClip clip, double weight, int slot) { }
    /** One graph scheduler; scalar and typed pose implementations supply only clip execution. */
    interface Execution<P> {
        P empty();
        P sample(List<WeightedClip> clips,double elapsed,MolangContext context);
        P blend(P from,P target,double progress,ScriptBudget budget);
        default Execution<P> copy() { return this; }
        default void begin(List<WeightedClip> clips,MolangContext context) { }
        default void beforeExit(List<WeightedClip> clips,double elapsed,long step,MolangContext context,List<EffectTimeline.Pending> effects) { }
        /**
         * Selects the state whose authored blend declaration governs a transition: the entering
         * state by default (YSM sets the beginning transition from the new state), or the leaving
         * state when {@code blend_via_shortest_path} asks for the outgoing duration.
         */
        default ControllerDefinition.State blendDeclaration(String source,String target,ControllerDefinition.State sourceState,ControllerDefinition.State targetState) {
            return targetState;
        }
        default boolean finished(WeightedClip animation,double elapsed) { return Double.isFinite(animation.clip.durationSeconds()) && elapsed>=animation.clip.durationSeconds(); }
        default void emit(WeightedClip animation,double start,double end,boolean initial,long step,MolangContext context,List<EffectTimeline.Pending> effects) {
            if (animation.weight>0) EffectTimeline.append(animation.clip,start,end,initial,step,effects,context.budget());
        }
        default void enter(String state,long step,MolangContext context,List<EffectTimeline.Pending> effects) { }
        /**
         * Emitted immediately before {@link #beforeExit} on a real state change: the reference stop
         * of the sounds the leaving state started, which precedes {@code on_exit}, the entering
         * {@code on_entry} and the entering state's {@code sound_effects}
         * ({@code BedrockAnimationController.transition}, BedrockAnimationController.java:266-285).
         */
        default void exitSounds(String state,long step,MolangContext context,List<EffectTimeline.Pending> effects) { }
        default boolean traverseInitialEmptyStates() { return false; }
    }
    private final ControllerDefinition definition;
    private final Execution<P> execution;
    private String state;
    private long enteredStep;
    private long currentStep;
    private List<WeightedClip> active = List.of();
    private P pose;
    private P blendFrom;
    private ControllerDefinition.State blendDeclaration;
    private double blendProgress = 1;

    ControllerRuntime(ControllerDefinition definition,Execution<P> execution) {
        this.definition=definition; this.execution=execution; pose=execution.empty(); blendFrom=pose;
    }
    private ControllerRuntime(ControllerRuntime<P> other) {
        definition = other.definition;
        execution = other.execution.copy();
        state = other.state;
        enteredStep = other.enteredStep;
        currentStep = other.currentStep;
        active = other.active;
        pose = other.pose;
        blendFrom = other.blendFrom;
        blendDeclaration = other.blendDeclaration;
        blendProgress = other.blendProgress;
    }
    ControllerRuntime<P> copy() { return new ControllerRuntime<>(this); }
    ControllerSnapshot snapshot() {
        return new ControllerSnapshot(state == null ? definition.initialState() : state, timeAt(currentStep), blendProgress);
    }
    double timeAt(long step) { return (step - enteredStep) / 60.0; }
    P pose() { return pose; }
    List<WeightedClip> activeClips() { return active; }
    MolangContext contextAt(MolangContext context, long step) {
        double elapsed = timeAt(step);
        boolean any = false;
        boolean all = true;
        boolean applied = false;
        for (WeightedClip animation : active) {
            if (animation.weight <= 0) continue;
            applied = true;
            boolean finished = execution.finished(animation,elapsed);
            any |= finished;
            all &= finished;
        }
        return context.overlayControllerState(elapsed, any || !applied, all);
    }
    /**
     * Re-samples the current controller state at the stored state time after a render-rate pure
     * physics pass modified variables used by animation keyframe expressions. Does not tick
     * transitions/weights, run scripts or emit effects.
     */
    void resampleAfterRenderPhysics(long step, MolangContext context) {
        if (state == null || active.isEmpty()) return;
        sample(step, context);
    }
    void initialize(MolangContext context, List<EffectTimeline.Pending> effects) {
        initialize(0, context, effects);
    }
    // A JSON slot can join a running collection. Effects use its global step;
    // timeAt(step) still starts the new state at local time zero.
    void initialize(long step, MolangContext context, List<EffectTimeline.Pending> effects) {
        enteredStep = currentStep = step;
        state = definition.initialState();
        run(definition.states().get(state).onEntry(), contextAt(context, step));
        execution.enter(state,step,contextAt(context,step),effects);
        weights(contextAt(context, step));
        execution.begin(active,contextAt(context,step));
        initialEffects(step, effects, contextAt(context,step));
        sample(step, context);
        if(execution.traverseInitialEmptyStates() && definition.states().get(state).animations().isEmpty()) tick(step,context,effects);
    }
    void tick(long step, MolangContext context, List<EffectTimeline.Pending> effects) {
        currentStep = step;
        ScriptBudget budget = context.budget();
        Set<String> visited = null;
        boolean transitioned = false;
        MolangContext lastSourceContext = null;
        while (true) {
            budget.step();
            ControllerDefinition.State source = definition.states().get(state);
            MolangContext sourceContext = contextAt(context, step);
            lastSourceContext = sourceContext;
            ControllerDefinition.Transition selected = null;
            for (ControllerDefinition.Transition transition : source.transitions()) {
                budget.step();
                if (transition.condition().evaluate(sourceContext) != 0) { selected = transition; break; }
            }
            if (selected == null || selected.target().equals(state)) break;
            ControllerDefinition.State target = definition.states().get(selected.target());
            if (target.animations().isEmpty()) {
                if (visited == null) {
                    visited = new HashSet<>(4);
                    visited.add(state);
                }
                if (!visited.add(selected.target())) {
                    throw new MolangException(MolangException.Reason.CONTROLLER_CYCLE, "Empty controller state cycle at " + selected.target());
                }
            }
            execution.exitSounds(state,step,sourceContext,effects);
            execution.beforeExit(active,timeAt(step),step,sourceContext,effects);
            run(source.onExit(), sourceContext);
            blendDeclaration = execution.blendDeclaration(state,selected.target(),source,target);
            state = selected.target();
            enteredStep = step;
            blendFrom = pose;
            MolangContext entryContext = contextAt(context, step);
            run(target.onEntry(), entryContext);
            execution.enter(state,step,entryContext,effects);
            weights(entryContext);
            MolangContext postWeight = contextAt(context, step);
            execution.begin(active,postWeight);
            initialEffects(step, effects, postWeight);
            transitioned = true;
            if (!target.animations().isEmpty()) break;
        }
        if (!transitioned) {
            weights(lastSourceContext);
            if (!active.isEmpty()) {
                MolangContext emitContext = contextAt(context, step);
                for (WeightedClip animation : active) {
                    budget.step();
                    execution.emit(animation,Math.max(0,timeAt(step-1)),timeAt(step),false,step,emitContext,effects);
                }
                sample(step, context, emitContext);
                return;
            }
            sample(step, context, lastSourceContext);
            return;
        }
        sample(step, context, contextAt(context, step));
    }
    private static void run(List<MolangProgram> scripts, MolangContext context) {
        for (MolangProgram script : scripts) { context.budget().step(); script.evaluate(context); }
    }
    private void weights(MolangContext context) {
        List<WeightedClip> result = new ArrayList<>();
        for (ControllerDefinition.ClipBinding binding : definition.states().get(state).animations()) {
            context.budget().step();
            double weight = Math.max(0, binding.weight().evaluate(context));
            result.add(new WeightedClip(definition.clips().get(binding.clip()), weight,result.size()));
        }
        active = List.copyOf(result);
    }
    private void initialEffects(long step, List<EffectTimeline.Pending> effects, MolangContext currentContext) {
        ScriptBudget budget=currentContext.budget();
        for (WeightedClip animation : active) {
            budget.step();
            execution.emit(animation,0,0,true,step,currentContext,effects);
        }
    }
    private void sample(long step,MolangContext context) {
        sample(step, context, contextAt(context, step));
    }
    private void sample(long step,MolangContext context,MolangContext sampleContext) {
        P target=execution.sample(active,timeAt(step),sampleContext);
        // The curve describes the outgoing weight over elapsed transition seconds, so the entering
        // weight comes from the declaration rather than from a linear elapsed/duration ramp.
        double elapsed=timeAt(step);
        blendProgress=blendDeclaration==null?1:blendDeclaration.blendTargetWeight(elapsed);
        pose=blendProgress==1?target:execution.blend(blendFrom,target,blendProgress,context.budget());
        // A curve may reach the entering state fully before its own last point, so the transition is
        // retired by elapsed duration, never by a momentary weight of one.
        if (blendDeclaration!=null && elapsed>=blendDeclaration.blendDurationSeconds()) {
            blendFrom=execution.empty(); blendDeclaration=null;
        }
    }
    static Execution<Map<String,Double>> scalarExecution() { return new ScalarExecution(); }
    private static final class ScalarExecution implements Execution<Map<String,Double>> {
    @Override public Map<String,Double> empty() { return Map.of(); }
    @Override public Map<String,Double> sample(List<WeightedClip> active,double elapsed,MolangContext context) {
        ScriptBudget budget=context.budget();
        Map<String, Double> target = new TreeMap<>();
        for (WeightedClip animation : active) {
            budget.step();
            if (animation.weight <= 0) continue;
            for (Map.Entry<String, KeyframeCurve> curve : new TreeMap<>(animation.clip.curves()).entrySet()) {
                budget.step();
                double value = MolangContext.finite(curve.getValue().sample(animation.clip.localTime(elapsed)) * animation.weight);
                target.merge(curve.getKey(), value, (a, b) -> MolangContext.finite(a + b));
                if (target.size() > 4096) throw new MolangException(MolangException.Reason.CAPACITY, "Controller output channel limit exceeded");
            }
        }
        return Map.copyOf(target);
    }
    @Override public Map<String,Double> blend(Map<String,Double> blendFrom,Map<String,Double> target,double blendProgress,ScriptBudget budget) {
        Set<String> names = new HashSet<>(blendFrom.keySet());
        names.addAll(target.keySet());
        if (names.size() > 4096) throw new MolangException(MolangException.Reason.CAPACITY, "Controller blended channel limit exceeded");
        Map<String, Double> blended = new TreeMap<>();
        for (String name : names) {
            budget.step();
            double value = blendFrom.getOrDefault(name, 0.0) * (1 - blendProgress) + target.getOrDefault(name, 0.0) * blendProgress;
            blended.put(name, MolangContext.finite(value));
        }
        return Map.copyOf(blended);
    }
    }
}
