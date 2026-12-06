package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Transactional fixed60Hz owner for a typed pose graph. Effects are data for a host to dispatch. */
public final class PoseAnimationController {
    private final long instanceId=SceneIdentity.next();
    private FixedStepClock clock;
    private ControllerRuntime<BonePose> controller;
    private ControllerRuntime<BonePose> initialController;
    private Map<String,Double> variables=Map.of();
    private long generation;
    private int maximumCatchUp;
    private long initialSeed;
    public synchronized long generation() { return generation; }
    private MolangState scriptState=new MolangState();
    public synchronized Map<String,MolangValue> typedVariables() { return scriptState.variables; }
    private long randomState;
    private long sequence;
    private PoseFrame lastFrame;
    private final Map<String,MolangProgram> functions;
    private final MolangHooks hooks;
    private final MolangVariableScope scope;
    public PoseAnimationController(PoseAnimationLibrary library,PoseControllerDefinition definition,BonePose bindPose,int maximumCatchUpSteps) {
        this(library,definition,bindPose,maximumCatchUpSteps,0);
    }
    public PoseAnimationController(PoseAnimationLibrary library,PoseControllerDefinition definition,BonePose bindPose,int maximumCatchUpSteps,long randomSeed) {
        this(library,definition,bindPose,maximumCatchUpSteps,randomSeed,Map.of(),MolangHooks.empty());
    }
    public PoseAnimationController(PoseAnimationLibrary library,PoseControllerDefinition definition,BonePose bindPose,int maximumCatchUpSteps,long randomSeed,
                                   Map<String,MolangProgram> functions,MolangHooks hooks) {
        this(library,definition,bindPose,maximumCatchUpSteps,randomSeed,functions,hooks,null);
    }
    /** @param scope entity-level {@code v.*} storage shared with the other owners of the same entity, or null for private storage */
    public PoseAnimationController(PoseAnimationLibrary library,PoseControllerDefinition definition,BonePose bindPose,int maximumCatchUpSteps,long randomSeed,
                                   Map<String,MolangProgram> functions,MolangHooks hooks,MolangVariableScope scope) {
        Objects.requireNonNull(library); Objects.requireNonNull(definition); Objects.requireNonNull(bindPose);
        this.functions=MolangContext.functionCopy(functions);this.hooks=Objects.requireNonNull(hooks);this.scope=scope;
        if(definition.library!=library) throw new IllegalArgumentException("Controller was decoded against another animation library");
        if(bindPose.boneCount()!=library.boneCount()) throw new IllegalArgumentException("Controller bind pose does not match skeleton");
        controller=new ControllerRuntime<>(definition.graph,new PoseClipExecution(library,bindPose,definition));
        initialController=controller.copy();
        maximumCatchUp=maximumCatchUpSteps; initialSeed=randomSeed;
        clock=new FixedStepClock(maximumCatchUpSteps); randomState=randomSeed;
    }
    public synchronized ControllerSnapshot controllerSnapshot() { return controller.snapshot(); }
    public synchronized PoseFrame evaluate(long frameId,long nowNanos,SceneInputs inputs,ScriptBudget budget) {
        if(frameId<0 || lastFrame!=null && frameId<lastFrame.frameId()) throw new IllegalArgumentException("Frame id must increase");
        if(lastFrame!=null && frameId==lastFrame.frameId()) return lastFrame;
        Objects.requireNonNull(inputs); Objects.requireNonNull(budget).step();
        FixedStepClock candidateClock=clock.copy();
        var advance=candidateClock.advance(nowNanos);
        if (lastFrame != null && advance.executedSteps() == 0 && hooks.afterFrame().isEmpty()) {
            budget.checkCancelled();
            PoseFrame frame = new PoseFrame(instanceId, generation, frameId, advance.totalSteps(),
                    advance.totalSteps() / 60.0, advance.interpolation(), advance.droppedSteps(),
                    lastFrame.animation(), lastFrame.animationTimeSeconds(), lastFrame.finished(),
                    lastFrame.pose(), lastFrame.variables(), List.of());
            clock = candidateClock;
            lastFrame = frame;
            return frame;
        }
        long firstStep=advance.totalSteps()-advance.executedSteps();
        var candidate=controller.copy();
        var context=new MolangContext(inputs,priorState(),functions,budget,randomState,hooks);
        List<EffectTimeline.Pending> pending=new ArrayList<>();
        if(lastFrame==null) {at(context,0).initializeHooks();candidate.initialize(at(context,0),pending);}
        for(int offset=1;offset<=advance.executedSteps();offset++) {
            budget.step(); long step=firstStep+offset;MolangContext stepContext=at(context,step);
            stepContext.beforeStepHooks();candidate.tick(step,stepContext,pending);stepContext.afterStepHooks();
        }
        MolangContext finalContext=at(context,advance.totalSteps());finalContext.afterFrameHooks();finalContext.flushDeferred();
        List<EffectCommand> effects=new ArrayList<>(pending.size());
        for(var effect:pending) {
            budget.step(); var cue=effect.cue();
            effects.add(new EffectCommand(instanceId,generation,Math.addExact(sequence,effects.size()),effect.step(),cue.kind(),cue.resource(),cue.parameters(),effect.arguments()));
        }
        context.appendEffects(effects,instanceId,generation,sequence);
        if(!inputs.effectsAllowed()) effects.clear();
        budget.checkCancelled(); var snapshot=candidate.snapshot();
        PoseFrame frame=new PoseFrame(instanceId,generation,frameId,advance.totalSteps(),advance.totalSteps()/60.0,
                advance.interpolation(),advance.droppedSteps(),snapshot.state(),snapshot.stateTimeSeconds(),false,candidate.pose(),context.variables(),effects);
        long nextSequence=Math.addExact(sequence,effects.size());
        MolangState nextScriptState=context.snapshot();
        clock=candidateClock; controller=candidate; variables=frame.variables(); scriptState=nextScriptState; randomState=context.randomState(); sequence=nextSequence; lastFrame=frame;
        if(scope!=null) scope.publish(nextScriptState.variables);
        return frame;
    }
    public synchronized void reset() {
        generation=Math.incrementExact(generation); clock=new FixedStepClock(maximumCatchUp);
        scriptState=scope==null?new MolangState():new MolangState(scope.variables(),new MolangPhysics()); variables=Map.of(); randomState=initialSeed;
        sequence=0; lastFrame=null; controller=initialController.copy();
    }
    /**
     * Frame entry state: the shared scope's committed variables when one is attached, with this
     * owner's own physics springs, so a {@code v.*} write from a sibling owner is visible while the
     * springs are advanced once per frame.
     */
    private MolangState priorState() {
        return scope==null?scriptState:new MolangState(scope.variables(),scriptState.physics);
    }
    private static MolangContext at(MolangContext context,long step) {
        return context.overlayKnown(Map.of("life_time",step/60.0,"delta_time",1.0/60));
    }
}
