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
    private CodedPoseMixer mixer, spareMixer;
    private MolangState scripts=new MolangState();
    private long random;
    private long generation;
    private long sequence;
    private CodedPoseFrame lastFrame;
    private TimelineBudget.Planner planner=new TimelineBudget.Planner();
    /**
     * Render-cadence physics mode (opt-in via {@link #renderRatePhysics(boolean)}). Controller
     * graphs and non-pure authored animation cues remain anchored to the 60 Hz animation step.
     * {@code ysm.first_order/second_order} filters and statically pure authored simulation clips
     * advance on every new render-clock evaluation, including frames that execute zero integer
     * steps, by the actual wall-clock delta between evaluations. Disabled by default so existing
     * hosts/tests retain the historic fixed-step contract until explicitly upgraded.
     */
    private boolean renderRatePhysics;
    /** Committed render-clock physics time in seconds; the filter table has been advanced to it. */
    private double renderPhysicsTime;
    /** Whether {@link #renderPhysicsLastNanos} holds a committed render-clock anchor. */
    private boolean renderPhysicsStarted;
    /** Nanosecond anchor of the last committed render evaluation. */
    private long renderPhysicsLastNanos;
    /** Whether the last committed evaluation actually ran the render-clock physics pass. */
    private boolean renderPhysicsApplied;
    private final long[] quarantineUntil;
    private final int[] failureBackoff;
    private int degradedStreak;
    private int recoverySkip;
    private long degradedFrames;
    private long controllerFailures;
    private AnimationFrameCost lastCost=new AnimationFrameCost(0,0,0,0,0,0,0,0,0,false,false,0,List.of(),List.of());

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
        quarantineUntil=new long[definitions.size()];failureBackoff=new int[definitions.size()];
    }
    /** Enables render-cadence physics for this owner and returns it. Opt-in; off by default. */
    public synchronized CodedAnimationCollection renderRatePhysics(boolean enabled) {
        renderRatePhysics=enabled;
        return this;
    }
    /** Whether render-cadence physics is enabled for this owner. */
    public synchronized boolean renderRatePhysics() {return renderRatePhysics;}
    /**
     * Whether the most recent committed evaluation of this owner ran the render-clock physics
     * pass and therefore produced a fresh pose on a fixed-step zero frame. A caller typically
     * reads this immediately after evaluate() to avoid applying legacy sub-step interpolation on
     * top of an already render-rate-resolved pose. Returns false for the default historic mode.
     */
    public synchronized boolean lastEvaluationAppliedRenderPhysics() {return renderPhysicsApplied;}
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
        Objects.requireNonNull(inputs);Objects.requireNonNull(budget);
        long totalBefore=budget.remainingSteps();
        var nextClock=clock.copy();var advance=nextClock.advance(nowNanos);
        renderPhysicsApplied=false;
        double renderTime=renderPhysicsTime;
        if(renderRatePhysics) {
            if(renderPhysicsStarted) {
                if(nowNanos<renderPhysicsLastNanos) throw new IllegalArgumentException("Render physics clock cannot regress");
                renderTime+=(nowNanos-renderPhysicsLastNanos)/1_000_000_000.0;
            } else {
                renderTime=Math.max(renderTime,advance.totalSteps()/60.0);
            }
        }
        if(recoverySkip>0 && advance.executedSteps()>0) return commitRecoverySkip(frameId,nextClock,advance,totalBefore,budget);
        try { budget.step(); }
        catch(MolangException failure) {
            if(failure.reason()==MolangException.Reason.STEPS)
                return commitDegraded(frameId,nextClock,advance,totalBefore,budget,new FrameMeter(definitions));
            throw failure;
        }
        boolean renderWork=renderRatePhysics && lastFrame!=null && renderTime>renderPhysicsTime && hasRenderPhysicsWork(members);
        if (lastFrame != null && advance.executedSteps() == 0 && hooks.afterFrame().isEmpty() && !renderWork) {
            budget.steps(members.size());
            budget.checkCancelled();
            var frame = new CodedPoseFrame(instanceId, generation, frameId, advance.totalSteps(),
                    advance.totalSteps() / 60.0, lastFrame.pose(), lastFrame.variables(),
                    lastFrame.controllers(), List.of());
            clock = nextClock; lastFrame = frame;
            lastCost=frameCost(frameId,advance,totalBefore,budget,List.of(),false,false,0);
            return frame;
        }
        var meter=new FrameMeter(definitions);
        boolean renderPassRan=false;
        try {
            var nextMixer=mixer.candidate(spareMixer);
            spareMixer=null;
            var nextMembers=new ArrayList<CodedPlayback>(members.size());
            for (int i = 0, n = members.size(); i < n; i++) nextMembers.add(members.get(i).copy());
            var context=new MolangContext(inputs,priorState(),functions,budget,random,hooks);
            context.timelinePlanner(planner);
            if(renderRatePhysics && lastFrame!=null) {
                context.physicsExternallyDriven(true);
                context.advancePhysics(renderTime);
            }
            for(var member:nextMembers)context.retainedDeferred(member.deferred.size());
            boolean applyOneShot=true;
            boolean firstPulse = true;
            if(lastFrame==null){context.initializeHooks();pulse(0,nextMembers,context,inputs.effectsAllowed(),inputs.controllerCommands(),nextMixer,true,firstPulse,meter);applyOneShot=false;firstPulse=false;}
            for(int offset=advance.executedSteps()-1;offset>=0;offset--){pulse(advance.totalSteps()-offset,nextMembers,context,inputs.effectsAllowed(),inputs.controllerCommands(),nextMixer,applyOneShot,firstPulse,meter);applyOneShot=false;firstPulse=false;}
            var finalContext=context.overlayLifeTime(advance.totalSteps()/60.0);finalContext.afterFrameHooks();finalContext.flushDeferred();
            if(renderRatePhysics && lastFrame!=null && renderTime>renderPhysicsTime) {
                renderPassRan=renderPhysicsPass(nextMembers,nextMixer,context,advance.totalSteps(),renderTime,renderTime-renderPhysicsTime);
            }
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
            clock=nextClock;members=nextMembers;spareMixer=mixer;mixer=nextMixer;scripts=nextScripts;random=nextRandom;sequence=nextSequence;lastFrame=frame;publish(nextScripts);
            if(renderRatePhysics) { renderPhysicsTime=renderTime; renderPhysicsLastNanos=nowNanos; renderPhysicsStarted=true; }
            renderPhysicsApplied=renderPassRan;
            degradedStreak=0;recoverySkip=0;
            lastCost=frameCost(frameId,advance,totalBefore,budget,meter.snapshot(),false,false,0);
            return frame;
        } catch(MolangException failure) {
            if(failure.reason()!=MolangException.Reason.STEPS) throw failure;
            return commitDegraded(frameId,nextClock,advance,totalBefore,budget,meter);
        }
    }

    /** Whether any committed member has an active, statically pure render-clock simulation. */
    private boolean hasRenderPhysicsWork(List<CodedPlayback> candidates) {
        for (var member : candidates) {
            if (member.jsonActive && member.jsonRuntime != null && member.jsonInitialized) {
                for (var weighted : member.jsonRuntime.activeClips()) {
                    if (weighted.weight()>0 && pureSimulationClip(library.clip(weighted.clip().name()))) return true;
                }
            } else if (!member.jsonActive && member.contributing && member.clip != null
                    && member.phase == CodedPlayback.Phase.RUNNING && pureSimulationClip(member.clip)) {
                return true;
            }
        }
        return false;
    }
    private boolean pureSimulationClip(PoseAnimationLibrary.Clip clip) {
        // Delayed clips keep their authored schedule/range path; take them over only when that
        // path can be suspended safely (currently only the immediate sub-step simulation clips).
        return clip != null && !clip.delayed() && planner.purePhysics(clip, functions);
    }

    /**
     * Runs every active pure render-clock simulation clip once for this render evaluation, after
     * the fixed 60 Hz controller/timeline transaction has prepared inputs. Under
     * {@link #renderRatePhysics(boolean)}, pure clips always execute at divisor 1 (never gated
     * by {@link TimelineBudget}'s fixed-step instruction or adaptive ceilings) so motion advances
     * smoothly on every render frame. First/second-order filters were advanced once to the render
     * clock time before the pulses; overlays read that state without advancing it. Cues are
     * impossible in a pure clip by classification. The affected members are resampled and the
     * candidate pose is remixed before publication.
     *
     * @return {@code true} if at least one active pure simulation pass executed and resampled
     */
    private boolean renderPhysicsPass(List<CodedPlayback> candidates, CodedPoseMixer candidateMixer, MolangContext context,
                                      long step, double lifeTime, double deltaTime) {
        StepTimelineDedup dedup = new StepTimelineDedup();
        StepTimelineDedup.State dedupState = new StepTimelineDedup.State();
        context.timelineDedup(dedup);
        boolean anyPoseChanged = false;
        for (int index=0; index<candidates.size(); index++) {
            var member=candidates.get(index);
            var definition=definitions.get(index);
            boolean pureCoded = !member.jsonActive && member.contributing && member.clip != null
                    && member.phase == CodedPlayback.Phase.RUNNING && pureSimulationClip(member.clip);
            List<PoseAnimationLibrary.Clip> pureJsonClips = List.of();
            if (member.jsonActive && member.jsonRuntime != null) {
                var list = new ArrayList<PoseAnimationLibrary.Clip>();
                for (var weighted : member.jsonRuntime.activeClips()) {
                    if (weighted.weight()<=0) continue;
                    var clip=library.clip(weighted.clip().name());
                    if (pureSimulationClip(clip)) list.add(clip);
                }
                pureJsonClips = list;
            }
            if (!pureCoded && pureJsonClips.isEmpty()) continue;
            // Under renderRatePhysics(true), pure simulation clips advance on every render frame
            // (effective divisor 1) rather than freezing on odd 60 Hz steps under TimelineBudget.
            // Legacy default mode (renderRatePhysics == false) never enters this pass.
            context.budget().step();
            MolangContext.Checkpoint checkpoint=context.checkpoint();
            dedupState.capture(dedup);
            try {
                var local=context.overlayMember(definition.name(),member.contextVariables,member.deferred,lifeTime,deltaTime,member.localTime,member.finished);
                if (pureCoded) {
                    planner.recordDivisor(member.clip.name(), true, 1);
                    long before=local.budget().remainingSteps();
                    boolean ran=false;
                    dedup.beginInvocation();
                    try {
                        ran=PoseClipTimeline.simulationPass(member.clip, step, local, lifeTime, deltaTime);
                    } finally {
                        if (ran) planner.record(member.clip.name(), true, Math.max(0,before-local.budget().remainingSteps()), true);
                    }
                }
                for (var clip: pureJsonClips) {
                    planner.recordDivisor(clip.name(), true, 1);
                    long before=local.budget().remainingSteps();
                    boolean ran=false;
                    dedup.beginInvocation();
                    try {
                        ran=PoseClipTimeline.simulationPass(clip, step, local, lifeTime, deltaTime);
                    } finally {
                        if (ran) planner.record(clip.name(), true, Math.max(0,before-local.budget().remainingSteps()), true);
                    }
                }
                member.resampleAfterRenderPhysics(local);
                anyPoseChanged = true;
            } catch (MolangException failure) {
                if (failure.reason()!=MolangException.Reason.STEPS) { member.anchorSource=null; throw failure; }
                context.restore(checkpoint);
                dedup.restore(dedupState);
                throw failure;
            }
        }
        if (anyPoseChanged) candidateMixer.mix(candidates, step, context.budget());
        return anyPoseChanged;
    }
    /** Latest immutable charge attribution for this owner. Reset replaces it with the ledger. */
    public synchronized AnimationFrameCost lastCost() { return lastCost; }
    /** Number of frames that had to be committed in a degraded state (clock advanced, old pose held). */
    public synchronized long degradedFrames() { return degradedFrames; }
    /** Number of controller executions contained by their independent quota (the frame still committed). */
    public synchronized long controllerFailures() { return controllerFailures; }

    private AnimationFrameCost frameCost(long frameId,FixedStepClock.Advance advance,long totalBefore,ScriptBudget budget,
                                         List<AnimationProgramCost> controllers,boolean degraded,boolean recoverySkipped,long recoveredSkippedSteps) {
        long total=Math.max(0,totalBefore-budget.remainingSteps());
        long controllerSum=0;
        for(var program:controllers) controllerSum+=program.chargedSteps();
        return new AnimationFrameCost(frameId,generation,advance.totalSteps(),advance.executedSteps(),advance.totalSteps(),advance.droppedSteps(),
                total,controllerSum,Math.max(0,total-controllerSum),degraded,recoverySkipped,recoveredSkippedSteps,controllers,planner.snapshot());
    }
    private List<CodedControllerSnapshot> committedSnapshots() {
        var snapshots=new ArrayList<CodedControllerSnapshot>(members.size());
        for(int index=0;index<members.size();index++) {
            var member=members.get(index);
            if(member.jsonActive) snapshots.add(new CodedControllerSnapshot(definitions.get(index).name(),member.jsonState,member.jsonStateTime,true));
            else snapshots.add(new CodedControllerSnapshot(definitions.get(index).name(),member.clip==null?"":member.clip.name(),member.localTime,member.contributing));
        }
        return snapshots;
    }
    private CodedPoseFrame degradedFrame(long frameId,long step) {
        var pose=lastFrame!=null?lastFrame.pose():bind;
        var variables=lastFrame!=null?lastFrame.variables():scripts.numericView();
        var controllers=lastFrame!=null?lastFrame.controllers():committedSnapshots();
        return new CodedPoseFrame(instanceId,generation,frameId,step,step/60.0,pose,variables,controllers,List.of());
    }
    private CodedPoseFrame commitDegraded(long frameId,FixedStepClock nextClock,FixedStepClock.Advance advance,long totalBefore,ScriptBudget budget,
                                          FrameMeter meter) {
        degradedStreak++; degradedFrames++;
        if(degradedStreak>=2) recoverySkip=Math.min(60,recoverySkip<=0?1:recoverySkip*2);
        clock=nextClock;
        // Render physics time is intentionally not updated on a degraded frame: the failed interval is retried next frame.
        var frame=degradedFrame(frameId,advance.totalSteps());
        lastFrame=frame;
        lastCost=frameCost(frameId,advance,totalBefore,budget,meter.snapshot(),true,false,0);
        return frame;
    }
    private CodedPoseFrame commitRecoverySkip(long frameId,FixedStepClock nextClock,FixedStepClock.Advance advance,long totalBefore,ScriptBudget budget) {
        long skipped=advance.executedSteps();
        recoverySkip--;
        clock=nextClock;
        var frame=degradedFrame(frameId,advance.totalSteps());
        lastFrame=frame;
        lastCost=frameCost(frameId,advance,totalBefore,budget,List.of(),true,true,skipped);
        return frame;
    }
    /** Shared scope variables when attached, with this collection's own physics springs. */
    private MolangState priorState() {
        return scope==null?scripts:new MolangState(scope.store(),scripts.physics);
    }
    private void pulse(long step,List<CodedPlayback> candidates,MolangContext context,boolean emit,Map<String,CodedControllerCommand> commands,CodedPoseMixer candidateMixer,boolean applyOneShot,boolean firstPulse,FrameMeter meter) {
        candidateMixer.beginPulse();
        double lifeTime = step / 60.0;
        StepTimelineDedup dedup = new StepTimelineDedup();
        StepTimelineDedup.State dedupState = new StepTimelineDedup.State();
        context=context.overlayStep(lifeTime,1.0/60);
        context.timelineDedup(dedup);
        context.beforeStepHooks();
        for(int index=0;index<candidates.size();index++) {
            context.budget().step();
            var member=candidates.get(index);
            var definition=definitions.get(index);
            meter.markPure(index, planner.purePhysics(member.clip, functions));
            if (step < quarantineUntil[index]) {
                meter.skip(index);
                continue;
            }
            // The engine samples and controller graph live in the candidate playback; a failed
            // program restores its own copy and the script state savepoint, leaving every other
            // controller and the rest of this frame untouched.
            CodedPlayback beforeMember=firstPulse?null:member.copy();
            MolangContext.Checkpoint checkpoint=context.checkpoint();
            dedupState.capture(dedup);
            long memberBefore=context.budget().remainingSteps();
            long allowance=programAllowance(context.budget(),candidates.size()-index-1);
            boolean quotaOpen=false;
            boolean degraded=false;
            dedup.beginInvocation();
            member.pulseStep=step;member.anchorSource=candidateMixer;
            var local=context.overlayMember(definition.name(),member.contextVariables,member.deferred,lifeTime,1.0/60,member.localTime,member.finished);
            context.budget().beginProgramQuota(allowance);quotaOpen=true;
            try {
                if (!member.tickJson(step, local, emit)) {
                    local.codedControl(member);
                    try {
                        CodedPlayDecision decision;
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
                        member.sample(step,decision,local,bind.boneCount(),emit);
                    } finally {local.codedControl(null); member.anchorSource=null;}
                }
            } catch(MolangException failure) {
                if (failure.reason()!=MolangException.Reason.STEPS || !context.budget().programQuotaExhausted()) {
                    member.anchorSource=null;
                    throw failure;
                }
                degraded=true;
                controllerFailures++;
                context.restore(checkpoint);
                dedup.restore(dedupState);
                candidates.set(index,beforeMember!=null?beforeMember:members.get(index).copy());
                quarantineUntil[index]=saturatedAdd(step,failureBackoff(index));
            } finally {
                if (quotaOpen) context.budget().endProgramQuota();
                member.anchorSource=null;
            }
            if (degraded) {
                meter.record(index,memberBefore-context.budget().remainingSteps(),true);
            } else {
                failureBackoff[index]=0;
                meter.record(index,memberBefore-context.budget().remainingSteps(),false);
            }
        }
        candidateMixer.mix(candidates,step,context.budget());
        context.afterStepHooks();
    }
    private static long saturatedAdd(long a,long b) {
        long sum=a+b;
        return ((a^sum)&(b^sum))<0?Long.MAX_VALUE:sum;
    }
    private int failureBackoff(int index) {
        int previous=failureBackoff[index];
        int next=previous==0?2:Math.min(600,previous*2);
        failureBackoff[index]=next;
        return next;
    }
    /** A single controller may spend at most half of a substantial frame meter, and never the reserve kept for later controllers. */
    private static long programAllowance(ScriptBudget budget,int remainingAfter) {
        long remaining=budget.remainingSteps();
        long maximum=budget.maximumSteps();
        if (remaining<=1) return 1;
        if (maximum<16384) return Math.max(1,remaining-Math.min(remaining/2,16L));
        long limit=Math.max(8192,maximum/2);
        long reserve=Math.min(remaining/2,1024L*Math.max(0,remainingAfter));
        return Math.max(1,Math.min(limit,remaining-reserve));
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
    private static final class FrameMeter {
        private static final class Stat {
            long steps;
            long executions;
            long skipped;
            boolean pure;
            boolean degraded;
        }
        private final String[] names;
        private final Stat[] stats;
        FrameMeter(List<CodedControllerDefinition> definitions) {
            names=new String[definitions.size()];
            stats=new Stat[definitions.size()];
            for(int i=0;i<stats.length;i++) { names[i]=definitions.get(i).name(); stats[i]=new Stat(); }
        }
        void markPure(int index,boolean pure) { stats[index].pure=pure; }
        void skip(int index) { stats[index].skipped++; }
        void record(int index,long charged,boolean degraded) {
            Stat stat=stats[index];
            stat.executions++;
            stat.steps+=Math.max(0,charged);
            stat.degraded|=degraded;
        }
        List<AnimationProgramCost> snapshot() {
            var result=new ArrayList<AnimationProgramCost>(stats.length);
            for(int i=0;i<stats.length;i++) {
                Stat stat=stats[i];
                result.add(new AnimationProgramCost(names[i],AnimationProgramCost.Kind.CONTROLLER,
                        stat.steps,stat.executions,stat.skipped,stat.pure,stat.degraded));
            }
            return List.copyOf(result);
        }
    }
    public synchronized void reset() {
        generation=Math.incrementExact(generation);spareMixer=null;clock=new FixedStepClock(maximumCatchUp);members=initial();mixer=new CodedPoseMixer(bind);
        scripts=scope==null?new MolangState():new MolangState(scope.store(),new MolangPhysics());random=seed;sequence=0;lastFrame=null;
        renderPhysicsTime=0;renderPhysicsLastNanos=0;renderPhysicsStarted=false;renderPhysicsApplied=false;
        java.util.Arrays.fill(quarantineUntil,0);java.util.Arrays.fill(failureBackoff,0);
        degradedStreak=0;recoverySkip=0;degradedFrames=0;controllerFailures=0;planner=new TimelineBudget.Planner();
        lastCost=new AnimationFrameCost(0,generation,0,0,0,0,0,0,0,false,false,0,List.of(),List.of());
    }
    /** Publishes the committed candidate state to the shared scope after a successful frame. */
    private void publish(MolangState committed) { if(scope!=null) scope.publish(committed.varStore); }
}
