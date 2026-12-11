package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Serial fixed60Hz coded collection. Every member participates in a single unpublished transaction. */
public final class CodedAnimationCollection {
    private final long instanceId=SceneIdentity.next();
    private final PoseAnimationLibrary library;
    private final BonePose bind;
    private final List<CodedControllerDefinition> definitions;
    private final int maximumCatchUp;
    private final long seed;
    private final Map<String,MolangProgram> functions;
    private final MolangHooks hooks;
    private final MolangVariableScope scope;
    private FixedStepClock clock;
    private List<CodedPlayback> members;
    private CodedPoseMixer mixer;
    private MolangState scripts=new MolangState();
    private long random;
    private long generation;
    private long sequence;
    private CodedPoseFrame lastFrame;

    public CodedAnimationCollection(PoseAnimationLibrary library,BonePose bind,List<CodedControllerDefinition> definitions,int maximumCatchUpSteps,long seed) {
        this(library,bind,definitions,maximumCatchUpSteps,seed,Map.of(),MolangHooks.empty());
    }
    public CodedAnimationCollection(PoseAnimationLibrary library,BonePose bind,List<CodedControllerDefinition> definitions,int maximumCatchUpSteps,long seed,
                                    Map<String,MolangProgram> functions,MolangHooks hooks) {
        this(library,bind,definitions,maximumCatchUpSteps,seed,functions,hooks,null);
    }
    /** @param scope entity-level {@code v.*} storage shared with the other owners of the same entity, or null for private storage */
    public CodedAnimationCollection(PoseAnimationLibrary library,BonePose bind,List<CodedControllerDefinition> definitions,int maximumCatchUpSteps,long seed,
                                    Map<String,MolangProgram> functions,MolangHooks hooks,MolangVariableScope scope) {
        this.functions=MolangContext.functionCopy(functions);this.hooks=Objects.requireNonNull(hooks);this.scope=scope;
        this.library=Objects.requireNonNull(library);this.bind=Objects.requireNonNull(bind);this.definitions=List.copyOf(definitions);
        if(bind.boneCount()!=library.boneCount()||definitions.size()>4096)throw new IllegalArgumentException("Invalid coded collection shape");
        var names=new HashSet<String>();for(var definition:this.definitions){if(!names.add(definition.name()))throw new IllegalArgumentException("Duplicate coded controller name");if(definition.jsonController()!=null&&definition.jsonController().library!=library)throw new IllegalArgumentException("Controller was decoded against another animation library");}
        maximumCatchUp=maximumCatchUpSteps;this.seed=seed;random=seed;clock=new FixedStepClock(maximumCatchUpSteps);members=initial();mixer=new CodedPoseMixer(bind);
    }
    private List<CodedPlayback> initial() {
        return definitions.stream().map(definition->new CodedPlayback(library,bind.boneCount(),definition.beginningTransitionTicks(),definition.additive(),bind,definition.jsonController())).toList();
    }
    public synchronized long generation() {return generation;}
    /** Returns the attached entity-level variable scope, or {@code null} when this collection owns private storage. */
    public MolangVariableScope variableScope() {return scope;}
    public synchronized Map<String,MolangValue> typedVariables() {return scripts.variables();}
    public synchronized CodedPoseFrame evaluate(long frameId,long nowNanos,SceneInputs inputs,ScriptBudget budget) {
        if(frameId<0||lastFrame!=null&&frameId<lastFrame.frameId())throw new IllegalArgumentException("Frame id must increase");
        if(lastFrame!=null&&frameId==lastFrame.frameId())return lastFrame;
        Objects.requireNonNull(inputs);Objects.requireNonNull(budget).step();
        var nextClock=clock.copy();var advance=nextClock.advance(nowNanos);
        if (lastFrame != null && advance.executedSteps() == 0 && hooks.afterFrame().isEmpty()) {
            budget.steps(members.size());
            budget.checkCancelled();
            var frame = new CodedPoseFrame(instanceId, generation, frameId, advance.totalSteps(),
                    advance.totalSteps() / 60.0, lastFrame.pose(), lastFrame.variables(),
                    lastFrame.controllers(), List.of());
            clock = nextClock;
            lastFrame = frame;
            return frame;
        }
        var nextMixer=mixer.copy();
        var nextMembers=new ArrayList<CodedPlayback>(members.size());
        for (int i = 0, n = members.size(); i < n; i++) nextMembers.add(members.get(i).copy());
        var context=new MolangContext(inputs,priorState(),functions,budget,random,hooks);
        for(var member:nextMembers)context.retainedDeferred(member.deferred.size());
        boolean applyOneShot=true;
        if(lastFrame==null){context.initializeHooks();pulse(0,nextMembers,context,inputs.effectsAllowed(),inputs.controllerCommands(),nextMixer,true);applyOneShot=false;}
        for(int offset=advance.executedSteps()-1;offset>=0;offset--){pulse(advance.totalSteps()-offset,nextMembers,context,inputs.effectsAllowed(),inputs.controllerCommands(),nextMixer,applyOneShot);applyOneShot=false;}
        var finalContext=context.overlayLifeTime(advance.totalSteps()/60.0);finalContext.afterFrameHooks();finalContext.flushDeferred();
        var snapshots=new ArrayList<CodedControllerSnapshot>(nextMembers.size());
        budget.steps(nextMembers.size());
        for(int index=0;index<nextMembers.size();index++) {
            var member=nextMembers.get(index);
            if (member.jsonActive) {
                snapshots.add(new CodedControllerSnapshot(definitions.get(index).name(),member.jsonState,member.jsonStateTime,true));
            } else {
                snapshots.add(new CodedControllerSnapshot(definitions.get(index).name(),member.clip==null?"":member.clip.name(),member.localTime,member.contributing));
            }
        }
        var pose=nextMixer.pose();
        var effects=new ArrayList<EffectCommand>();context.appendEffects(effects,instanceId,generation,sequence);
        if(!inputs.effectsAllowed())effects.clear();
        long nextSequence=Math.addExact(sequence,effects.size());
        var nextScripts=context.snapshot();long nextRandom=context.randomState();budget.checkCancelled();
        var frame=new CodedPoseFrame(instanceId,generation,frameId,advance.totalSteps(),advance.totalSteps()/60.0,pose,nextScripts.numericView(),snapshots,effects);
        clock=nextClock;members=nextMembers;mixer=nextMixer;scripts=nextScripts;random=nextRandom;sequence=nextSequence;lastFrame=frame;publish(nextScripts);return frame;
    }
    /** Shared scope variables when attached, with this collection's own physics springs. */
    private MolangState priorState() {
        return scope==null?scripts:new MolangState(scope.store(),scripts.physics);
    }
    private void pulse(long step,List<CodedPlayback> candidates,MolangContext context,boolean emit,Map<String,CodedControllerCommand> commands,CodedPoseMixer candidateMixer,boolean applyOneShot) {
        candidateMixer.beginPulse();
        double lifeTime = step / 60.0;
        StepTimelineDedup dedup = new StepTimelineDedup();
        context=context.overlayStep(lifeTime,1.0/60);
        context.timelineDedup(dedup);
        context.beforeStepHooks();
        for(int index=0;index<candidates.size();index++) {
            context.budget().step();var member=candidates.get(index);var definition=definitions.get(index);member.pulseStep=step;member.anchorSource=candidateMixer;
            dedup.beginInvocation();
            var local=context.overlayMember(definition.name(),member.contextVariables,member.deferred,lifeTime,1.0/60,member.localTime,member.finished);
            if (member.tickJson(step, local, emit)) {
                continue;
            }
            local.codedControl(member);
            CodedPlayDecision decision;
            try {
                CodedControllerCommand command=commands.get(definition.name());
                if (command!=null) {
                    if (applyOneShot) {
                        if (command.resetPlayback()) member.resetPlayback();
                        if (command.reload()) member.reload();
                    }
                    if (command.transitionTicks()>=0) member.transition(command.transitionTicks());
                    member.speed(command.speed());
                    if (!command.animation().isEmpty()) member.select(command.animation(),command.loopMode());
                    if (command.decision()!=CodedPlayDecision.BYPASS) {
                        decision=command.decision();
                    } else {
                        int result=definition.predicate()==null?5:(int)definition.predicate().evaluate(local);
                        decision=switch(result){case 2->CodedPlayDecision.CONTINUE;case 3->CodedPlayDecision.STOP;case 4->CodedPlayDecision.PAUSE;default->CodedPlayDecision.BYPASS;};
                        if(decision==CodedPlayDecision.BYPASS)decision=fallback(definition.fallback(),local,member);
                    }
                } else {
                    member.speed(1.0);
                    int result=definition.predicate()==null?5:(int)definition.predicate().evaluate(local);
                    decision=switch(result){case 2->CodedPlayDecision.CONTINUE;case 3->CodedPlayDecision.STOP;case 4->CodedPlayDecision.PAUSE;default->CodedPlayDecision.BYPASS;};
                    if(decision==CodedPlayDecision.BYPASS)decision=fallback(definition.fallback(),local,member);
                }
            } finally {local.codedControl(null); member.anchorSource=null;}
            member.sample(step,decision,local,bind.boneCount(),emit);
        }
        candidateMixer.mix(candidates,step,context.budget());
        context.afterStepHooks();
    }
    private static CodedPlayDecision fallback(CodedFallbackPlan plan,MolangContext context,CodedControl control) {
        for(var branch:plan.branches()) {
            context.budget().step();if(branch.condition()!=null&&branch.condition().evaluate(context)==0)continue;
            for(var action:branch.actions()) {
                context.budget().step();
                if(action instanceof CodedAction.SelectAnimation select)control.select(select.name(),select.mode());
                else if(action instanceof CodedAction.BeginningTransition transition)control.transition(transition.ticks());
                else if(action instanceof CodedAction.Reset)control.resetPlayback();
                else if(action instanceof CodedAction.Reload)control.reload();
            }
            return branch.decision();
        }
        throw new IllegalStateException("Missing terminal fallback");
    }
    public synchronized void reset() {
        generation=Math.incrementExact(generation);clock=new FixedStepClock(maximumCatchUp);members=initial();mixer=new CodedPoseMixer(bind);
        scripts=scope==null?new MolangState():new MolangState(scope.store(),new MolangPhysics());random=seed;sequence=0;lastFrame=null;
    }
    /** Publishes the committed candidate state to the shared scope after a successful frame. */
    private void publish(MolangState committed) { if(scope!=null) scope.publish(committed.varStore); }
}
