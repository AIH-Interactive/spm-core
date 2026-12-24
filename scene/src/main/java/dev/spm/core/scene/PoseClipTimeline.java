package dev.spm.core.scene;

import java.util.List;
import java.util.Map;

/** Shared typed-clip instructions and effects; scripts execute only in the frame's candidate context. */
final class PoseClipTimeline {
    /** One 60 Hz animation step in seconds: the threshold below which a looping clip is a per-step script. */
    static final double STEP_SECONDS=1.0/60.0;
    private PoseClipTimeline() { }
    static void range(PoseAnimationLibrary.Clip clip,double start,double end,boolean initial,long step,
                      MolangContext context,List<EffectTimeline.Pending> effects) {
        int dispatched=0;
        for (var event:clip.events()) {
            context.budget().step();
            double epsilon=4*Math.max(Math.ulp(event.time()),Math.max(Math.ulp(start),Math.ulp(end)));
            if (!(initial?event.time()==0:event.time()>start+epsilon && event.time()<=end+epsilon)) continue;
            if (!context.claimTimelineEvent(event)) continue;
            if (++dispatched>4096) throw new MolangException(MolangException.Reason.CAPACITY,"Too many animation events in one step");
            MolangContext local=context.overlayEvent(event.time(),step/60.0,1.0/60);
            runInstructions(event, local);
            if (event.sound()!=null) sound(event.sound(),step,effects);
            if (event.particle()!=null) particle(event.particle(),event.particleLocator(),step,effects);
        }
    }
    private static final int OUTCOME_NOOP = 0;
    private static final int OUTCOME_EXECUTED = 1;
    private static final int OUTCOME_BUDGET_SKIPPED = -1;

    static void append(PoseAnimationLibrary.Clip clip,double start,double end,boolean initial,long step,
                       MolangContext context,List<EffectTimeline.Pending> effects) {
        if(clip==null || clip.events().isEmpty()) return;
        TimelineBudget.Planner planner=context.timelinePlanner();
        if(planner==null) { appendMeasured(clip,start,end,initial,step,context,effects,null,false); return; }
        boolean pure=planner.purePhysics(clip,context.functions());
        if (context.physicsExternallyDriven() && pure && !clip.delayed()) {
            // Pure authored simulations run once per render evaluation in renderPhysicsPass;
            // fixed-step authored tracks still sample but the timeline must not integrate twice.
            context.budget().step();
            return;
        }
        long before=context.budget().remainingSteps();
        int outcome=OUTCOME_NOOP;
        try {
            outcome=appendMeasured(clip,start,end,initial,step,context,effects,planner,pure);
        } finally {
            if(outcome==OUTCOME_EXECUTED) {
                planner.record(clip.name(),pure,before-context.budget().remainingSteps(),true);
            } else if(outcome==OUTCOME_BUDGET_SKIPPED) {
                planner.record(clip.name(),pure,before-context.budget().remainingSteps(),false);
            }
        }
    }
    private static int appendMeasured(PoseAnimationLibrary.Clip clip,double start,double end,boolean initial,long step,
                                      MolangContext context,List<EffectTimeline.Pending> effects,
                                      TimelineBudget.Planner planner,boolean pure) {
        List<PoseAnimationLibrary.Event> events=clip.events();
        boolean looping=clip.loop()==PoseAnimationLibrary.Loop.LOOP && Double.isFinite(clip.duration());
        if(looping && !initial && clip.duration()<STEP_SECONDS) {
            // A looping clip shorter than one 60 Hz step is a per-step script (YSM ribbon/cloth physics:
            // animation_length 0.01, one authored pass split over a couple of events). A step covers more
            // than one of its cycles, and every cycle is identical by construction, so running the whole
            // authored pass once is both sufficient and correct — whereas the ordinary window walk below
            // integrates the same state update 1.67x (measured on 火花 v1.0: 150 531-step frames).
            int instructions=clip.timelineInstructions();
            int divisor=planner==null?TimelineBudget.divisorFor(instructions)
                    :planner.divisorFor(clip.name(),instructions,pure,step);
            if(divisor>1 && Math.floorMod(step,divisor)!=0) {
                // Dropped on purpose and never replayed (see TimelineBudget): the script is a simulation
                // step, not an authored event, so nothing is lost by not running this one.
                context.budget().step();
                return OUTCOME_BUDGET_SKIPPED;
            }
            // The cycle the step ends in. Every event of that cycle runs, including the ones whose time is
            // later inside the cycle: for a script this short, "later inside this cycle" is under 10 ms
            // away, and skipping them would drop the body of the script (火花: 10 026 of 10 938 statements)
            // for good instead of delaying it.
            long cycle=Math.max(0L,(long)Math.floor(end/clip.duration()));
            return dispatchCycle(clip,events,cycle,step,context,effects,true,0,0,initial)?OUTCOME_EXECUTED:OUTCOME_NOOP;
        }
        long first=looping?Math.max(0,(long)Math.floor(start/clip.duration())-1):0;
        long last=looping?Math.addExact((long)Math.floor(end/clip.duration()),1):0;
        boolean dispatchedAny=false;
        for(long cycle=first;cycle<=last;cycle++) {
            context.budget().step();
            dispatchedAny|=dispatchCycle(clip,events,cycle,step,context,effects,false,start,end,initial);
        }
        return dispatchedAny?OUTCOME_EXECUTED:OUTCOME_NOOP;
    }

    /**
     * Runs one cycle of a clip's timeline.
     *
     * @param whole when {@code true} (a per-step script cycle) every event of the cycle runs;
     *              otherwise only the events whose occurrence lands inside {@code (start, end]}
     */
    private static boolean dispatchCycle(PoseAnimationLibrary.Clip clip,List<PoseAnimationLibrary.Event> events,
                                         long cycle,long step,MolangContext context,
                                         List<EffectTimeline.Pending> effects,boolean whole,
                                         double start,double end,boolean initial) {
        double duration=clip.duration();
        boolean looping=clip.loop()==PoseAnimationLibrary.Loop.LOOP && Double.isFinite(duration);
        int dispatched=0;
        for(var event:events) {
            context.budget().step();
            double occurrence=(looping?cycle*duration:0)+event.time();
            if(!whole) {
                double epsilon=4*Math.max(Math.ulp(occurrence),Math.max(Math.ulp(start),Math.ulp(end)));
                if(!(initial?occurrence==0:occurrence>start+epsilon && occurrence<=end+epsilon)) continue;
            }
            if(!context.claimTimelineEvent(event)) continue;
            if(++dispatched>4096) throw new MolangException(MolangException.Reason.CAPACITY,"Too many animation events in one step");
            MolangContext local=context.overlayEvent(event.time(),step/60.0,1.0/60);
            runInstructions(event, local);
            if(event.sound()!=null) sound(event.sound(),step,effects);
            if(event.particle()!=null) particle(event.particle(),event.particleLocator(),step,effects);
        }
        return dispatched>0;
    }
    /**
     * One render-rate pass of a pure authored simulation clip. Every authored timeline event runs
     * in source order regardless of where the sub-frame cycle happens to sit in the 60 Hz step.
     * Pure clips cannot contain sound/particle cues or host-visible effects, so the pass appends no
     * commands; it only updates candidate variables (including first/second-order filters).
     */
    static boolean simulationPass(PoseAnimationLibrary.Clip clip, long step, MolangContext context,
                                  double lifeTime, double deltaTime) {
        if (clip == null || clip.events().isEmpty()) return false;
        int dispatched = 0;
        for (var event : clip.events()) {
            context.budget().step();
            if (!context.claimTimelineEvent(event)) continue;
            if (++dispatched > 4096) throw new MolangException(MolangException.Reason.CAPACITY, "Too many animation events in one render pass");
            MolangContext local = context.overlayEvent(event.time(), lifeTime, deltaTime);
            runInstructions(event, local);
        }
        return dispatched > 0;
    }
    private static void runInstructions(PoseAnimationLibrary.Event event, MolangContext local) {
        List<MolangProgram> instructions = event.instructions();
        int n = instructions.size();
        if (n == 0) return;
        local.varStore.cachedFrozen = null;
        ScriptBudget budget = local.budget();
        int[] depth = budget.depthState();
        budget.beginLease(depth);
        MolangProgram.Evaluation eval = MolangProgram.acquireEval(local, depth);
        try {
            if (n > 1) {
                MolangBytecode batch = event.fusedBatch();
                if (batch != null
                        && depth[0] + batch.maxTreeDepth <= budget.maximumDepth()
                        && depth[2] + batch.maxTreeDepth <= 512) {
                    batch.execute(eval, MolangBytecode.MODE_VOID, 0, 0, 0, 0);
                    return;
                }
            }
            for (int i = 0; i < n; i++) {
                budget.stepFast(depth);
                instructions.get(i).evaluateReused(eval);
            }
        } finally {
            MolangProgram.releaseEval(eval);
            budget.endLease(depth);
        }
    }
    static void sound(String resource,long step,List<EffectTimeline.Pending> effects) {
        if(effects.size()>=4096) throw new MolangException(MolangException.Reason.CAPACITY,"Too many effects in one frame");
        effects.add(new EffectTimeline.Pending(step,new AnimationClip.Cue(0,"sound",resource,Map.of())));
    }
    /**
     * Controller-scoped "stop the sounds this controller started" instruction, the Core equivalent of
     * the reference {@code ControllerContext.soundManager().stopAllPlayingSounds()} that every state
     * transition issues before the entering state's {@code sound_effects} play
     * ({@code BedrockAnimationController.transition}, BedrockAnimationController.java:266, then
     * 281-285).
     * <p>
     * The cue is spelled with the Host-visible {@code ysm.stop_all_sounds} request name in both the
     * kind and resource slot because that is the only sound-stop form a host already understands;
     * a private cue kind would be rejected by a host that switches on the effect resource.
     */
    static void stopSounds(long step,List<EffectTimeline.Pending> effects) {
        if(effects.size()>=4096) throw new MolangException(MolangException.Reason.CAPACITY,"Too many effects in one frame");
        effects.add(new EffectTimeline.Pending(step,new AnimationClip.Cue(0,"ysm.stop_all_sounds","ysm.stop_all_sounds",Map.of())));
    }
    static void particle(String resource,long step,List<EffectTimeline.Pending> effects) {
        particle(resource,null,step,effects);
    }
    static void particle(String resource,String locator,long step,List<EffectTimeline.Pending> effects) {
        if(effects.size()>=4096) throw new MolangException(MolangException.Reason.CAPACITY,"Too many effects in one frame");
        List<MolangValue> args = (locator != null && !locator.isEmpty()) ? List.of(MolangValue.text(locator)) : List.of();
        effects.add(new EffectTimeline.Pending(step,new AnimationClip.Cue(0,"particle",resource,Map.of()),args));
    }
}
