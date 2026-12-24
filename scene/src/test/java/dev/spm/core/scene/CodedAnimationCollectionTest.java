package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CodedAnimationCollectionTest {
    @Test void delayedJsonStartKeepsTheSharedClockButStartsLocalTimeAtZero() {
        var lib = library(obj("a", obj("loop", true, "animation_length", 1,
                "timeline", obj("0", "v.started=q.life_time;"))));
        var json = obj("animation_controllers", obj("late", obj("initial_state", "idle",
                "states", obj("idle", obj("animations", List.of("a"))))));
        var graph = PoseControllerDefinition.decode(json, "late", lib, budget());
        var playback = new CodedPlayback(lib, 1, 0, false, BonePose.identity(1), graph);
        var context = new MolangContext(Map.of(),Map.of(),Map.of(),budget());
        assertTrue(playback.tickJson(2, context.overlayStep(2.0/60, 1.0/60), true));
        assertEquals(0, playback.jsonStateTime);
        assertTrue(playback.tickJson(3, context.overlayStep(3.0/60, 1.0/60), true));
        assertEquals(1.0/60, playback.jsonStateTime, 1e-9);
    }
    @Test void collectionResetStartsANewGenerationAndRetiresOldEffects() {
        var library=library(obj("a",obj("loop",true,"animation_length",1,"sound_effects",obj("0","start.sound"))));
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(controller("main","ctrl.set_animation('a'); return 2;","a")),60,42);
        var old=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());var cursor=new EffectCursor();
        assertEquals(1,cursor.claim(old,owner.generation()).size());owner.reset();
        assertTrue(cursor.claim(old,owner.generation()).isEmpty());
        var fresh=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(old.instanceId(),fresh.instanceId());assertEquals(old.generation()+1,fresh.generation());
        assertEquals(1,cursor.claim(fresh,owner.generation()).size());assertTrue(cursor.claim(fresh).isEmpty());
    }
    @Test void playOnceEmitsItsFinalCueOnceWhileHoldRetainsTheLastPose() {
        var library=library(obj("short",obj("loop",false,"animation_length",.05,"bones",obj("root",obj("position",List.of(0,16,0))),"sound_effects",obj("0.05","final.sound"))));
        var once=new CodedAnimationCollection(library,BonePose.identity(1),List.of(controller("main","ctrl.set_animation('short',11); return 2;","short")),60,42);
        assertTrue(once.evaluate(0,0,new SceneInputs(Map.of()),budget()).effects().isEmpty());
        var end=once.evaluate(1,50_000_000,new SceneInputs(Map.of()),budget());
        assertEquals(1,end.effects().size());assertEquals("final.sound",end.effects().get(0).resource());
        assertTrue(once.evaluate(2,66_666_667,new SceneInputs(Map.of()),budget()).effects().isEmpty());
        var hold=new CodedAnimationCollection(library,BonePose.identity(1),List.of(controller("main","ctrl.set_animation('short',12); return 2;","short")),60,42);
        hold.evaluate(0,0,new SceneInputs(Map.of()),budget());
        var held=hold.evaluate(1,500_000_000,new SceneInputs(Map.of()),budget());
        assertEquals(.05,held.controllers().get(0).animationTimeSeconds(),1e-8);
        assertTrue(held.controllers().get(0).contributing());assertEquals(1,held.pose().translations()[1]);
    }
    @Test void failingDeferredStopRollsBackAndRetriesTheCommittedQueueExactlyOnce() {
        var library=library(obj("a",obj("loop",true,"animation_length",1,"timeline",obj("0","ysm.defer('local',1)"))));
        var hooks=new MolangHooks(List.of(),List.of(),List.of(),List.of(),List.of(MolangProgram.compile("v.drained=(v.drained??0)+args[0]; q.fail?math.sqrt(-1):0")),List.of());
        var definition=controller("main","q.stop?0:ctrl.set_animation('a'); return q.stop?3:2;","a");
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(definition),60,42,Map.of(),hooks);
        var initial=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertThrows(MolangException.class,()->owner.evaluate(1,16_666_667,new SceneInputs(Map.of("stop",1.0,"fail",1.0)),budget()));
        assertSame(initial,owner.evaluate(0,0,new SceneInputs(Map.of()),budget()));assertFalse(owner.typedVariables().containsKey("drained"));
        var retried=owner.evaluate(1,16_666_667,new SceneInputs(Map.of("stop",1.0)),budget());assertEquals(1,retried.variables().get("drained"));
        assertEquals(1,owner.evaluate(2,33_333_334,new SceneInputs(Map.of("stop",1.0)),budget()).variables().get("drained"));
    }
    @Test void deferredCapacityIsSharedByAllMembersOfOneCandidate() {
        String source="loop(q.calls,ysm.defer('local',1)); ctrl.set_animation('a'); return 2;";
        var owner=owner(controller("first",source,"a"),controller("second",source,"a"));
        var initial=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        var generous=new ScriptBudget(1_000_000,128,new dev.spm.core.api.CancellationToken());
        var failure=assertThrows(MolangException.class,()->owner.evaluate(1,16_666_667,new SceneInputs(Map.of("calls",3000.0)),generous));
        assertEquals(MolangException.Reason.CAPACITY,failure.reason());
        assertSame(initial,owner.evaluate(0,0,new SceneInputs(Map.of()),budget()));
        assertDoesNotThrow(()->owner.evaluate(1,16_666_667,new SceneInputs(Map.of("calls",1500.0)),new ScriptBudget(1_000_000,128,new dev.spm.core.api.CancellationToken())));
        var retainedFailure=assertThrows(MolangException.class,()->owner.evaluate(2,33_333_334,new SceneInputs(Map.of("calls",1000.0)),new ScriptBudget(1_000_000,128,new dev.spm.core.api.CancellationToken())));
        assertEquals(MolangException.Reason.CAPACITY,retainedFailure.reason());
        assertDoesNotThrow(()->owner.evaluate(2,33_333_334,new SceneInputs(Map.of()),budget()));
    }
    @Test void renderRatePhysicsAdvancesFirstOrderOnEveryRenderEvaluationIncludingZeroStepFrames() {
        var lib=library(obj("sim",obj("loop",true,"animation_length",0.01,
                "timeline",obj("0","v.total=(v.total??0)+1; v.level=ysm.first_order('r',q.target,0.06);"))));
        var play=Map.of("sim",CodedControllerCommand.play("sim",CodedLoopMode.LOOP,0,1.0));
        var legacy=new CodedAnimationCollection(lib,BonePose.identity(1),List.of(CodedControllerDefinition.hostDriven("sim",0)),60,42).renderRatePhysics(false);
        var render=new CodedAnimationCollection(lib,BonePose.identity(1),List.of(CodedControllerDefinition.hostDriven("sim",0)),60,42).renderRatePhysics(true);
        assertFalse(legacy.renderRatePhysics());assertTrue(render.renderRatePhysics());
        // Both begin at t=0 with an empty filter table. The first injected value returns the input
        // and seeds the filter state (whose internal position starts at 0).
        CodedPoseFrame oldInitial=legacy.evaluate(0,0,renderInputs(play,10),budget());
        CodedPoseFrame newInitial=render.evaluate(0,0,renderInputs(play,10),budget());
        assertEquals(10.0,oldInitial.variables().get("level"));assertEquals(10.0,newInitial.variables().get("level"));
        long frame=1; double expected=0.0; double previousTarget=0.0;
        CodedPoseFrame priorRender=newInitial; long priorNanos=0;
        for(int renderIndex=1;renderIndex<=144;renderIndex++) {
            long now=Math.round(renderIndex*(1_000_000_000.0/144.0));
            double target=renderIndex<8?10.0:20.0;
            var a=legacy.evaluate(frame,now,renderInputs(play,target),budget());
            var b=render.evaluate(frame,now,renderInputs(play,target),budget());
            double dt=(now-priorNanos)/1e9;
            // Advance uses the filter's previous input (valid due to the timeline order), exactly
            // as MolangPhysics.advance does before the rest of this evaluation supplies a new input.
            expected += (Math.min(dt,0.06)/0.06)*(previousTarget-expected);

            if(renderIndex%12==0) {
                assertEquals(expected,b.variables().get("level"),1e-9,"render at "+renderIndex);
                assertEquals(renderIndex+1,b.variables().get("total"),0.0);
            }
            if(renderIndex>=9&&renderIndex<=12) {
                // These 144Hz frames fall between two 60Hz integer steps: the legacy owner repeats
                // its previous pose/level while render-rate physics advances smoothly every frame.
                assertTrue(b.step()==a.step(),"same fixed animation step");
                assertTrue(b.variables().get("level")>priorRender.variables().get("level"),"render physics at "+renderIndex);
                assertTrue(b.variables().get("total").doubleValue()>a.variables().get("total").doubleValue(),"authored pass runs on zero-step frames, not only fixed pulses");
                assertTrue(render.lastEvaluationAppliedRenderPhysics(),"host can skip legacy pose interpolation after a render-rate physics pass");
                assertFalse(legacy.lastEvaluationAppliedRenderPhysics());
            }
            priorRender=b; priorNanos=now; previousTarget=target; frame++;
        }
        assertEquals(145.0,priorRender.variables().get("total"));
    }
    @Test void renderRatePhysicsRunsSecondOrderFiltersAndResamplesAuthoredBoneTracksPerRenderFrame() {
        var lib=library(obj("spring",obj("loop",true,"animation_length",0.01,
                "bones",obj("root",obj("rotation",List.of("v.wobble",0,0),"position",List.of(0,"v.wobble * 0.05",0))),
                "timeline",obj("0","v.wobble=ysm.second_order('bone_spring',q.target,2,0.8,0);"))));
        var play=Map.of("spring",CodedControllerCommand.play("spring",CodedLoopMode.LOOP,0,1.0));
        var legacy=new CodedAnimationCollection(lib,BonePose.identity(1),List.of(CodedControllerDefinition.hostDriven("spring",0)),60,42).renderRatePhysics(false);
        var render=new CodedAnimationCollection(lib,BonePose.identity(1),List.of(CodedControllerDefinition.hostDriven("spring",0)),60,42).renderRatePhysics(true);
        legacy.evaluate(0,0,renderInputs(play,15),budget());
        render.evaluate(0,0,renderInputs(play,15),budget());
        long frame=1;
        var prevPose=render.evaluate(frame,1000,renderInputs(play,15),budget());
        frame++;
        // 240Hz: frames 2..3 stay between the same two 60Hz integer steps (step 0).
        for(int r=2;r<=8;r++) {
            long now=Math.round(r*(1_000_000_000.0/240.0));
            var oldFrame=legacy.evaluate(frame,now,renderInputs(play,15),budget());
            var newFrame=render.evaluate(frame,now,renderInputs(play,15),budget());
            if(r>=3) {
                assertEquals(oldFrame.step(),newFrame.step());
                assertTrue(newFrame.variables().get("wobble")>prevPose.variables().get("wobble"),"second-order filter advances during zero-step render frames");
                assertTrue(newFrame.pose().rotations()[0]!=prevPose.pose().rotations()[0],"bone rotation track must read the updated render variable");
                assertTrue(newFrame.pose().translations()[1]!=prevPose.pose().translations()[1],"bone position track must read the updated render variable");
            }

            if(newFrame.step()==oldFrame.step()) assertTrue(render.lastEvaluationAppliedRenderPhysics());
            prevPose=newFrame; frame++;
        }
    }
    private static SceneInputs renderInputs(Map<String,CodedControllerCommand> play,double target) {
        return new SceneInputs(Map.of("target",target),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),play);
    }
    @Test void renderRatePhysicsIgnoresTimelineBudgetForHighInstructionPureClips() {
        TimelineBudget.reset();
        try {
            // > 4000 instructions (spread across 40 events to stay under the 128-instruction-per-event cap)
            // so TimelineBudget.divisorFor() returns >= 2 under the default 4000 budget.
            Map<String,dev.spm.core.api.ModelDocument.JsonValue> timeline=new java.util.LinkedHashMap<>();
            List<dev.spm.core.api.ModelDocument.JsonValue> firstEvent=new java.util.ArrayList<>();
            firstEvent.add(new dev.spm.core.api.ModelDocument.JsonString("v.ticks=(v.ticks??0)+1;"));
            firstEvent.add(new dev.spm.core.api.ModelDocument.JsonString("v.dt=q.delta_time;"));
            for(int i=0;i<105;i++) firstEvent.add(new dev.spm.core.api.ModelDocument.JsonString("t.x="+i+";"));
            firstEvent.add(new dev.spm.core.api.ModelDocument.JsonString("v.level=ysm.first_order('heavy',q.target,0.2);"));
            timeline.put("0",new dev.spm.core.api.ModelDocument.JsonArray(firstEvent));
            for(int e=1;e<40;e++) {
                List<dev.spm.core.api.ModelDocument.JsonValue> batch=new java.util.ArrayList<>();
                for(int i=0;i<105;i++) batch.add(new dev.spm.core.api.ModelDocument.JsonString("t.x="+(e*105+i)+";"));
                timeline.put(String.format(java.util.Locale.ROOT,"%.5f",e*0.0002),new dev.spm.core.api.ModelDocument.JsonArray(batch));
            }
            var lib=library(obj("heavy",obj("loop",true,"animation_length",0.01,
                    "bones",obj("root",obj("rotation",List.of("v.level",0,0))),
                    "timeline",new dev.spm.core.api.ModelDocument.JsonObject(timeline))));
            var clip=lib.clip("heavy");
            assertTrue(clip.timelineInstructions()>TimelineBudget.DEFAULT_INSTRUCTIONS_PER_STEP);
            assertTrue(TimelineBudget.divisorFor(clip.timelineInstructions())>=2);
            // Also enable adaptive spreading to confirm render-rate pure clips ignore both ceilings.
            TimelineBudget.adaptiveStepsPerStep(100);
            var play=Map.of("heavy",CodedControllerCommand.play("heavy",CodedLoopMode.LOOP,0,1.0));
            var generous=new ScriptBudget(5_000_000L,256,new dev.spm.core.api.CancellationToken());
            var render=new CodedAnimationCollection(lib,BonePose.identity(1),
                    List.of(CodedControllerDefinition.hostDriven("heavy",0)),60,42).renderRatePhysics(true);
            var legacy=new CodedAnimationCollection(lib,BonePose.identity(1),
                    List.of(CodedControllerDefinition.hostDriven("heavy",0)),60,42).renderRatePhysics(false);
            var renderPrev=render.evaluate(0,0,renderInputs(play,10),generous);
            legacy.evaluate(0,0,renderInputs(play,10),new ScriptBudget(5_000_000L,256,new dev.spm.core.api.CancellationToken()));
            assertFalse(render.lastEvaluationAppliedRenderPhysics());
            for(int f=1;f<144;f++) {
                long now=Math.round(f*(1_000_000_000.0/144.0));
                double target=f<72?25.0:50.0;
                var frame=render.evaluate(f,now,renderInputs(play,target),new ScriptBudget(5_000_000L,256,new dev.spm.core.api.CancellationToken()));
                legacy.evaluate(f,now,renderInputs(play,target),new ScriptBudget(5_000_000L,256,new dev.spm.core.api.CancellationToken()));
                assertTrue(render.lastEvaluationAppliedRenderPhysics(),"frame "+f+" must run render physics");
                assertFalse(legacy.lastEvaluationAppliedRenderPhysics());
                assertEquals(f+1.0,frame.variables().get("ticks"),0.0,"frame "+f+" must execute without odd-step freeze");
                if(f>=2) {
                    assertTrue(frame.pose().rotations()[0]!=renderPrev.pose().rotations()[0],
                            "bone rotation must advance on every frame including odd steps: f="+f);
                }
                renderPrev=frame;
            }
            var usage=render.lastCost().timelines().stream()
                    .filter(u->u.programId().equals("heavy")).findFirst().orElseThrow();
            assertTrue(usage.purePhysics());
            assertEquals(144,usage.executions());
            assertEquals(0,usage.skipped());
            assertEquals(1,usage.lastDivisor());
            var legacyUsage=legacy.lastCost().timelines().stream()
                    .filter(u->u.programId().equals("heavy")).findFirst().orElseThrow();
            assertTrue(legacyUsage.lastDivisor()>=2);
            assertTrue(legacyUsage.skipped()>0);
        } finally {
            TimelineBudget.reset();
        }
    }
    @Test void lastEvaluationAppliedRenderPhysicsIsFalseWhenNoPureSimulationRuns() {
        var lib=library(obj(
                "nonpure",obj("loop",true,"animation_length",1.0,
                        "timeline",obj("0","v.np=(v.np??0)+1;")),
                "pure",obj("loop",true,"animation_length",0.01,
                        "timeline",obj("0","v.p=(v.p??0)+1; v.lv=ysm.first_order('p',q.target,0.06);"))));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("slot",0)),60,42).renderRatePhysics(true);
        // Idle (no clip selected)
        owner.evaluate(0,0,renderInputs(Map.of(),10),budget());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        owner.evaluate(1,7_000_000L,renderInputs(Map.of(),10),budget());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        owner.evaluate(2,17_000_000L,renderInputs(Map.of(),10),budget());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        // Non-pure clip active (both zero-step and step frames)
        var nonPure=Map.of("slot",CodedControllerCommand.play("nonpure",CodedLoopMode.LOOP,0,1.0));
        owner.evaluate(3,34_000_000L,renderInputs(nonPure,10),budget());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        owner.evaluate(4,41_000_000L,renderInputs(nonPure,10),budget());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        // Pure clip paused (not contributing)
        var paused=Map.of("slot",new CodedControllerCommand(CodedPlayDecision.PAUSE,"pure",CodedLoopMode.LOOP,0,1.0,false,false));
        owner.evaluate(5,51_000_000L,renderInputs(paused,10),budget());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        owner.evaluate(6,58_000_000L,renderInputs(paused,10),budget());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        // Pure clip actively running -> true
        var active=Map.of("slot",CodedControllerCommand.play("pure",CodedLoopMode.LOOP,0,1.0));
        owner.evaluate(7,68_000_000L,renderInputs(active,10),budget());
        assertTrue(owner.lastEvaluationAppliedRenderPhysics());
        owner.evaluate(8,75_000_000L,renderInputs(active,10),budget());
        assertTrue(owner.lastEvaluationAppliedRenderPhysics());
    }
    @Test void renderPhysicsClockResetsCleanlyAndDegradedFrameDoesNotAdvanceTime() {
        var lib=library(obj("sim",obj("loop",true,"animation_length",0.01,
                "timeline",obj("0","v.ticks=(v.ticks??0)+1; v.dt=q.delta_time; v.lv=ysm.first_order('d',q.target,0.06);"))));
        var play=Map.of("sim",CodedControllerCommand.play("sim",CodedLoopMode.LOOP,0,1.0));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("sim",0)),60,42).renderRatePhysics(true);
        var f0=owner.evaluate(0,0,renderInputs(play,10),budget());
        assertEquals(1.0,f0.variables().get("ticks"));
        // Tiny budget exhausts STEPS so frame 1 commits degraded and must NOT advance renderPhysicsTime.
        var tiny=new ScriptBudget(3,64,new dev.spm.core.api.CancellationToken());
        var degraded=owner.evaluate(1,10_000_000L,renderInputs(play,20),tiny);
        assertTrue(owner.lastCost().degraded());
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        assertEquals(1.0,degraded.variables().get("ticks"));
        // Frame 2 at 25ms must observe the full accumulated 0.025s interval from t=0.
        var recovered=owner.evaluate(2,25_000_000L,renderInputs(play,20),budget());
        assertFalse(owner.lastCost().degraded());
        assertTrue(owner.lastEvaluationAppliedRenderPhysics());
        assertEquals(2.0,recovered.variables().get("ticks"));
        assertEquals(0.025,recovered.variables().get("dt"),1e-9);
        // Reset clears render physics clock so timestamps can restart cleanly at 0.
        owner.reset();
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        var afterReset=owner.evaluate(0,0,renderInputs(play,10),budget());
        assertEquals(f0.generation()+1,afterReset.generation());
        assertEquals(1.0,afterReset.variables().get("ticks"));
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        var afterResetNext=owner.evaluate(1,8_000_000L,renderInputs(play,20),budget());
        assertTrue(owner.lastEvaluationAppliedRenderPhysics());
        assertEquals(2.0,afterResetNext.variables().get("ticks"));
        assertEquals(0.008,afterResetNext.variables().get("dt"),1e-9);
    }
    @Test void renderRatePhysicsJsonControllerExecutesPureClipOncePerRenderFrame() {
        var lib=library(obj("jsim",obj("loop",true,"animation_length",0.01,
                "bones",obj("root",obj("rotation",List.of("v.wobble",0,0))),
                "timeline",obj("0","v.ticks=(v.ticks??0)+1; v.wobble=ysm.first_order('j',q.target,0.06);"))));
        // Duplicate clip listing in the same state verifies dedup prevents double execution & double counting.
        var json=obj("animation_controllers",obj("jc",obj(
                "initial_state","run",
                "states",obj("run",obj("animations",List.of("jsim","jsim"))))));
        var graph=PoseControllerDefinition.decode(json,"jc",lib,budget());
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("jc",0,false,graph)),60,42).renderRatePhysics(true);
        var prev=owner.evaluate(0,0,renderInputs(Map.of(),10),budget());
        assertEquals(1.0,prev.variables().get("ticks"));
        assertFalse(owner.lastEvaluationAppliedRenderPhysics());
        for(int f=1;f<144;f++) {
            long now=Math.round(f*(1_000_000_000.0/144.0));
            double target=f<72?30.0:60.0;
            var frame=owner.evaluate(f,now,renderInputs(Map.of(),target),budget());
            assertTrue(owner.lastEvaluationAppliedRenderPhysics(),"json frame "+f);
            assertEquals(f+1.0,frame.variables().get("ticks"),0.0,"json frame "+f+" must execute exactly once");
            if(f>=2) {
                assertTrue(frame.pose().rotations()[0]!=prev.pose().rotations()[0],"json pose advances at frame "+f);
            }
            prev=frame;
        }
        var usage=owner.lastCost().timelines().stream()
                .filter(u->u.programId().equals("jsim")).findFirst().orElseThrow();
        assertTrue(usage.purePhysics());
        assertEquals(144,usage.executions());
        assertEquals(0,usage.skipped());
        assertEquals(1,usage.lastDivisor());
    }
    @Test void renderRatePhysicsPureClipWithAuthorFunctionIsNotPoisonedByFrameMeter() {
        var fns=Map.of("step_fn",MolangProgram.compile("return args[0]+1;"));
        var lib=library(obj("fsim",obj("loop",true,"animation_length",0.01,
                "timeline",obj("0","v.ticks=fn.step_fn(v.ticks??0); v.lv=ysm.first_order('fn',q.target,0.06);"))));
        var play=Map.of("fsim",CodedControllerCommand.play("fsim",CodedLoopMode.LOOP,0,1.0));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("fsim",0)),60,42,fns,MolangHooks.empty()).renderRatePhysics(true);
        var f0=owner.evaluate(0,0,renderInputs(play,10),budget());
        assertEquals(1.0,f0.variables().get("ticks"));
        var f1=owner.evaluate(1,7_000_000L,renderInputs(play,20),budget());
        assertTrue(owner.lastEvaluationAppliedRenderPhysics());
        assertEquals(2.0,f1.variables().get("ticks"));
        var usage=owner.lastCost().timelines().stream()
                .filter(u->u.programId().equals("fsim")).findFirst().orElseThrow();
        assertTrue(usage.purePhysics());
        assertEquals(2,usage.executions());
        assertEquals(0,usage.skipped());
        assertEquals(1,usage.lastDivisor());
    }
    private static PoseAnimationLibrary clips() {
        return library(obj("a",obj("loop",true,"animation_length",1,"bones",obj("root",obj("position",List.of(0,16,0)))),
                "b",obj("loop",true,"animation_length",1,"bones",obj("root",obj("position",List.of(0,32,0))))));
    }
    private static CodedFallbackPlan fallback(String animation) {
        return new CodedFallbackPlan(List.of(new CodedFallbackPlan.Branch(null,
                List.of(new CodedAction.SelectAnimation(animation,CodedLoopMode.CLIP_DEFAULT)),CodedPlayDecision.CONTINUE)));
    }
    private static CodedControllerDefinition controller(String name,String script,String fallback) {
        return new CodedControllerDefinition(name,MolangProgram.compile(script),fallback(fallback),0);
    }
    private static CodedAnimationCollection owner(CodedControllerDefinition... controllers) {
        return new CodedAnimationCollection(clips(),BonePose.identity(1),List.of(controllers),60,42);
    }
    @Test void initialPredicateSelectsAndSamplesTheSameUnpublishedCandidate() {
        var owner=owner(controller("main","ctrl.set_animation('a'); return ctrl.state_continue;","b"));
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(1,frame.pose().translations()[1]);
        assertEquals("a",frame.controllers().get(0).selectedClip());
        assertTrue(frame.effects().isEmpty());
        assertSame(frame,owner.evaluate(0,999_999_999,new SceneInputs(Map.of()),budget()));
        assertThrows(UnsupportedOperationException.class,()->frame.controllers().clear());
    }
    @Test void nestedTypedFunctionsKeepArgumentsAndReturnValuesInsideTheCandidate() {
        var functions=Map.of("outer",MolangProgram.compile("return fn.inner(args[0])+1;"),
                "inner",MolangProgram.compile("return args[0]+1;"),"name",MolangProgram.compile("return args[0];"));
        var definition=controller("main","v.result=fn.outer(3); v.clip=fn.name('a'); ctrl.set_animation(v.clip); return 2;","b");
        var owner=new CodedAnimationCollection(clips(),BonePose.identity(1),List.of(definition),60,42,functions,MolangHooks.empty());
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(5,frame.variables().get("result"));
        assertEquals(MolangValue.text("a"),owner.typedVariables().get("clip"));
        assertEquals("a",frame.controllers().get(0).selectedClip());
        assertEquals(1,frame.pose().translations()[1]);
        assertFalse(frame.variables().containsKey("arg0"));
    }
    @Test void missingOptionalFunctionDoesNotEvaluateItsArguments() {
        var owner=owner(controller("main","v.result=fn.absent(v.unwanted=1); ctrl.set_animation('a'); return 2;","b"));
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertFalse(frame.variables().containsKey("unwanted"));
        assertFalse(frame.variables().containsKey("result"));
        assertEquals("a",frame.controllers().get(0).selectedClip());
    }
    @Test void bypassRunsFrozenFallbackAfterScriptMutationsAndZeroStepDoesNotRepeat() {
        var owner=owner(controller("main","v.calls=(v.calls??0)+1; ctrl.set_animation('a'); return ctrl.state_bypass;","b"));
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(2,frame.pose().translations()[1]);assertEquals(1,frame.variables().get("calls"));
        var zero=owner.evaluate(1,1,new SceneInputs(Map.of()),budget());
        assertEquals(1,zero.variables().get("calls"));
        assertEquals(2,owner.evaluate(2,16_666_667,new SceneInputs(Map.of()),budget()).variables().get("calls"));
    }
    @Test void rejectedInitialCandidateDoesNotPublishSelectionOrVariables() {
        var owner=owner(controller("main","v.calls=(v.calls??0)+1; ctrl.set_animation(q.fail?'missing':'a'); q.fail ? math.sqrt(-1) : 0; return 2;","b"));
        assertThrows(MolangException.class,()->owner.evaluate(0,0,new SceneInputs(Map.of("fail",1.0)),budget()));
        assertTrue(owner.typedVariables().isEmpty());
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(1,frame.variables().get("calls"));assertEquals(1,frame.pose().translations()[1]);
    }
    @Test void inactiveControlAndEmptySelectionSkipArguments() {
        var context=new MolangContext(Map.of(),Map.of(),Map.of(),budget());
        assertEquals(MolangValue.missing(),MolangProgram.compile("ctrl.set_animation(v.unwanted=1)").evaluateValue(context));
        assertTrue(context.typedVariables().isEmpty());
        var owner=owner(controller("main","ctrl.set_animation('',v.unwanted=1); ctrl.set_animation('a'); return 2;","b"));
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertFalse(frame.variables().containsKey("unwanted"));assertEquals(1,frame.pose().translations()[1]);
    }
    @Test void entityVariablesAreSharedButAnimationContextsAreIndependent() {
        var owner=owner(controller("a","ctrl.set_animation('a'); v.shared=(v.shared??0)+1; c.local=(c.local??0)+1; v.a=c.local; return 2;","a"),
                controller("b","ctrl.set_animation('b'); v.seen=v.shared; c.local=(c.local??0)+10; v.b=c.local; return 2;","b"));
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(1,frame.variables().get("seen"));assertEquals(1,frame.variables().get("a"));assertEquals(10,frame.variables().get("b"));
        var next=owner.evaluate(1,16_666_667,new SceneInputs(Map.of()),budget());
        assertEquals(1,next.variables().get("a"));assertEquals(10,next.variables().get("b"));
        var third=owner.evaluate(2,33_333_334,new SceneInputs(Map.of()),budget());assertEquals(2,third.variables().get("a"));assertEquals(20,third.variables().get("b"));
    }
    @Test void scopedHostRequestsAndEffectsPreserveOriginalArgumentsAndRollbackAllMembers() {
        var owner=owner(controller("a","v.count=(v.count??0)+1; ysm.bone_glow('Case',1); ysm.play_sound(0,'same'); return 2;","a"),
                controller("b","ysm.play_sound(0,'same'); return 2;","b"));
        var args=List.<MolangValue>of(MolangValue.number(0),MolangValue.text("same"));
        var sampled=new java.util.HashMap<MolangBindings.Call,MolangValue>();
        for(String scope:List.of("a","b")) {
            var failure=assertThrows(MolangException.class,()->owner.evaluate(0,0,new SceneInputs(Map.of(),new MolangBindings(Map.of(),sampled)),budget()));
            var request=failure.bindingRequest().orElseThrow();assertEquals(scope,request.controllerScope());assertEquals(args,request.arguments());
            sampled.put(request,MolangValue.bool(true));assertTrue(owner.typedVariables().isEmpty());
        }
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of(),new MolangBindings(Map.of(),sampled)),budget());
        assertEquals(1,frame.variables().get("count"));
        assertEquals(List.of("a","a","b"),frame.effects().stream().map(EffectCommand::controllerScope).toList());
        var cursor=new EffectCursor();assertEquals(3,cursor.claim(frame,owner.generation()).size());assertTrue(cursor.claim(frame).isEmpty());
    }
    @Test void sameSelectionIsIdempotentReloadOnlyWaitsForNextSelectionAndLoopOverridesApply() {
        var owner=owner(controller("main","q.reload ? ctrl.indicate_reload() : 0; q.select ? ctrl.set_animation('a',q.mode) : 0; return 2;","b"));
        owner.evaluate(0,0,new SceneInputs(Map.of("select",1.0,"mode",12.0)),budget());
        var first=owner.evaluate(1,16_666_667,new SceneInputs(Map.of("select",1.0,"mode",12.0)),budget());
        assertEquals(1.0/60,first.controllers().get(0).animationTimeSeconds(),1e-9);
        var reload=owner.evaluate(2,33_333_334,new SceneInputs(Map.of("reload",1.0)),budget());
        assertEquals("a",reload.controllers().get(0).selectedClip());assertEquals(2.0/60,reload.controllers().get(0).animationTimeSeconds(),1e-9);
        var restart=owner.evaluate(3,50_000_000,new SceneInputs(Map.of("select",1.0,"mode",12.0)),budget());
        assertEquals(0,restart.controllers().get(0).animationTimeSeconds());
    }
    @Test void pauseAdvancesWithoutContributionAndStopFadesBeforeIdle() {
        var owner=owner(controller("main","q.stop?0:ctrl.set_animation('a'); return q.pause?4:q.stop?3:2;","b"));
        owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        var paused=owner.evaluate(1,16_666_667,new SceneInputs(Map.of("pause",1.0)),budget());
        assertFalse(paused.controllers().get(0).contributing());assertEquals(8.0/9,paused.pose().translations()[1],1e-6);assertEquals(1.0/60,paused.controllers().get(0).animationTimeSeconds(),1e-9);
        var resumed=owner.evaluate(2,33_333_334,new SceneInputs(Map.of()),budget());assertEquals(1,resumed.pose().translations()[1]);
        var stop=owner.evaluate(3,50_000_000,new SceneInputs(Map.of("stop",1.0)),budget());assertEquals(1,stop.pose().translations()[1]);
        var ending=owner.evaluate(4,66_666_667,new SceneInputs(Map.of("stop",1.0)),budget());
        assertTrue(ending.pose().translations()[1]>0&&ending.pose().translations()[1]<1);
    }
    @Test void beginningTransitionUsesTwentyTickUnitsAndScaleIsImmediate() {
        var definition=new CodedControllerDefinition("main",MolangProgram.compile("ctrl.set_animation('a'); return 2;"),fallback("b"),1);
        var owner=owner(definition);
        assertEquals(0,owner.evaluate(0,0,new SceneInputs(Map.of()),budget()).pose().translations()[1]);
        assertEquals(1.0/3,owner.evaluate(1,16_666_667,new SceneInputs(Map.of()),budget()).pose().translations()[1],1e-6);
        assertEquals(1,owner.evaluate(2,50_000_000,new SceneInputs(Map.of()),budget()).pose().translations()[1],1e-6);
    }
    @Test void timelineInstructionsAndDeferredContextFlushOnlyAtPlaybackBoundary() {
        var library=library(obj("a",obj("loop",true,"animation_length",0.05,"bones",obj("root",obj("position",List.of(0,16,0))),
                "timeline",obj("0","ysm.defer('ignored',1); c.value=7; v.starts=(v.starts??0)+1;"),"sound_effects",obj("0","test.sound"))));
        var hooks=new MolangHooks(List.of(),List.of(),List.of(),List.of(),List.of(MolangProgram.compile("v.drained=(v.drained??0)+args[0]; v.context=c.value")),List.of());
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(controller("main","ctrl.set_animation('a'); return 2;","a")),60,42,Map.of(),hooks);
        var first=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(1,first.variables().get("starts"));assertFalse(first.variables().containsKey("drained"));
        assertEquals("main",first.effects().get(0).controllerScope());
        assertEquals(1,owner.evaluate(1,16_666_667,new SceneInputs(Map.of()),budget()).variables().get("starts"));
        var loop=owner.evaluate(2,66_666_667,new SceneInputs(Map.of()),budget());
        assertEquals(1,loop.variables().get("drained"));assertEquals(7,loop.variables().get("context"));assertEquals(2,loop.variables().get("starts"));
    }
    @Test void stopDrainsMemberDeferredCallsBeforeClearingItsContext() {
        var library=library(obj("a",obj("loop",true,"animation_length",1,"timeline",obj("0","c.marker=7; ysm.defer('ignored',c.marker)"))));
        var hooks=new MolangHooks(List.of(),List.of(),List.of(),List.of(),List.of(MolangProgram.compile("v.drained=args[0]; v.context=c.marker")),List.of());
        var definition=controller("main","q.stop?0:ctrl.set_animation('a'); return q.stop?3:2;","a");
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(definition),60,42,Map.of(),hooks);
        owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        var stopped=owner.evaluate(1,16_666_667,new SceneInputs(Map.of("stop",1.0)),budget());
        assertEquals(7,stopped.variables().get("drained"));
        assertEquals(7,stopped.variables().get("context"));
    }
    @Test void lateMemberFailureDiscardsTimelineEffectsAndSharedMeterIsNotRefunded() {
        var library=library(obj("a",obj("loop",true,"animation_length",1,"timeline",obj("0","v.start=(v.start??0)+1;"),"sound_effects",obj("0","test.sound"))));
        var definitions=List.of(controller("a","v.roll=math.random(0,100); ctrl.set_animation('a'); return 2;","a"),controller("b","q.fail ? math.sqrt(-1) : 0; return 2;","a"));
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),definitions,60,42);
        var meter=budget();long before=meter.remainingSteps();
        assertThrows(MolangException.class,()->owner.evaluate(0,0,new SceneInputs(Map.of("fail",1.0)),meter));
        assertTrue(owner.typedVariables().isEmpty());assertTrue(meter.remainingSteps()<before);
        var retry=owner.evaluate(0,0,new SceneInputs(Map.of()),meter);
        assertEquals(1,retry.variables().get("start"));assertEquals(1,retry.effects().size());assertEquals(0,retry.effects().get(0).sequence());
        var clean=new CodedAnimationCollection(library,BonePose.identity(1),definitions,60,42).evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(clean.variables(),retry.variables());assertEquals(clean.controllers(),retry.controllers());
        assertArrayEquals(clean.pose().rotations(),retry.pose().rotations());
        assertArrayEquals(clean.pose().translations(),retry.pose().translations());
        assertArrayEquals(clean.pose().scales(),retry.pose().scales());assertEquals(clean.effects().size(),retry.effects().size());
        for(int i=0;i<clean.effects().size();i++) {
            var a=clean.effects().get(i);var b=retry.effects().get(i);
            assertEquals(a.sequence(),b.sequence());assertEquals(a.step(),b.step());assertEquals(a.kind(),b.kind());
            assertEquals(a.resource(),b.resource());assertEquals(a.parameters(),b.parameters());assertEquals(a.arguments(),b.arguments());
            assertEquals(a.controllerScope(),b.controllerScope());
        }
    }
    @Test void codedMaskCompositionOverridesOnlyDrivenChannelsAndEndingRevealsLowerLayer() {
        var library=library(obj("a",obj("loop",true,"animation_length",1,"bones",obj("root",obj("position",List.of(0,16,0),"rotation",List.of(0,0,90),"scale",2))),
                "b",obj("loop",true,"animation_length",1,"bones",obj("root",obj("position",List.of(0,32,0),"scale",3)))));
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(controller("a","ctrl.set_animation('a'); return 2;","a"),
                controller("b","q.stop?0:ctrl.set_animation('b'); return q.stop?3:2;","b")),60,42);
        var initial=owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        assertEquals(2,initial.pose().translations()[1]);assertEquals(Math.PI/2,initial.pose().rotations()[2],1e-6);assertEquals(3,initial.pose().scales()[0]);
        owner.evaluate(1,16_666_667,new SceneInputs(Map.of("stop",1.0)),budget());
        var ending=owner.evaluate(2,33_333_334,new SceneInputs(Map.of("stop",1.0)),budget());
        assertEquals(2-1.0/9,ending.pose().translations()[1],1e-6);assertEquals(3-1.0/9,ending.pose().scales()[0],1e-6);
    }
    @Test void physicsKeysAreSharedWithinTheEntityLaneAndSeparateAcrossOwners() {
        var a=controller("a","v.a=ysm.first_order('same',1); return 2;","a");
        var b=controller("b","v.b=ysm.first_order('same',9); return 2;","b");
        var frame=owner(a,b).evaluate(0,0,new SceneInputs(Map.of()),budget());assertEquals(0,frame.variables().get("b")); // Existing Core filter returns its stored initial position on a repeated same-step key.
        var preview=owner(b).evaluate(0,0,new SceneInputs(Map.of()),budget());assertEquals(9,preview.variables().get("b"));
    }
    @Test void resettingLastDrivenControllerUsesModelChannelResetTransition() {
        var owner=owner(controller("main","q.reset?ctrl.reset():ctrl.set_animation('a'); return 2;","a"));
        owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        var first=owner.evaluate(1,16_666_667,new SceneInputs(Map.of("reset",1.0)),budget());
        assertEquals(8.0/9,first.pose().translations()[1],1e-6);
        assertEquals(7.0/9,owner.evaluate(2,33_333_334,new SceneInputs(Map.of("reset",1.0)),budget()).pose().translations()[1],1e-6);
    }
    @Test void negativeAndNonFiniteTransitionLengthsAreIgnoredWhilePreservingPriorValue() {
        var definition=new CodedControllerDefinition("main",MolangProgram.compile(
                "ctrl.set_beginning_transition_length(-5); ctrl.set_animation('a'); return 2;"),
                fallback("b"),1);
        var owner=owner(definition);
        assertEquals(0,owner.evaluate(0,0,new SceneInputs(Map.of()),budget()).pose().translations()[1]);
        // Preserves the 1-tick (1/20s = 3 steps at 60Hz) transition despite negative call.
        assertEquals(1.0/3,owner.evaluate(1,16_666_667,new SceneInputs(Map.of()),budget()).pose().translations()[1],1e-6);
        var playback=new CodedPlayback(clips(),1,1);
        playback.transition(-5);
        playback.transition(Double.NaN);
        playback.transition(Double.POSITIVE_INFINITY);
        assertEquals(1.0,playback.transitionTicks);
    }
    @Test void codedPredicatesObserveAnimTimeFinishedQueriesAndBeforeStepHookArguments() {
        var library=library(obj("short",obj("loop",false,"animation_length",0.05,"bones",obj("root",obj("position",List.of(0,16,0))))));
        var hooks=new MolangHooks(List.of(),List.of(MolangProgram.compile("v.tickcalls=(v.tickcalls??0)+1; v.lastshouldtick=args[0];")),
                List.of(),List.of(),List.of(),List.of());
        var definition=controller("main","v.seentime=q.anim_time; v.allfin=q.all_animations_finished; v.anyfin=q.any_animation_finished; ctrl.set_animation('short',11); return 2;","short");
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(definition),60,42,Map.of(),hooks);
        var inputs=new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,
                Map.of(MolangHooks.Phase.BEFORE_STEP,List.of(MolangValue.bool(true))));
        var f0=owner.evaluate(0,0,inputs,budget());
        assertEquals(1,f0.variables().get("tickcalls"));
        assertEquals(1,f0.variables().get("lastshouldtick"));
        assertEquals(1,f0.variables().get("allfin"));
        assertEquals(1,f0.variables().get("anyfin"));
        // Zero-step frame does not re-run BEFORE_STEP hooks.
        var zero=owner.evaluate(1,1,inputs,budget());
        assertEquals(1,zero.variables().get("tickcalls"));
        // Step 1 (1/60s < 0.05s): clip is actively running so finished queries are false; snapshot advances to 1/60s.
        var playing=owner.evaluate(2,16_666_667,inputs,budget());
        assertEquals(0,playing.variables().get("allfin"));
        assertEquals(0,playing.variables().get("anyfin"));
        assertEquals(1.0/60,playing.controllers().get(0).animationTimeSeconds(),1e-6);
        // Step 2 predicate sees the prior step's localTime (1/60s).
        var second=owner.evaluate(3,33_333_334,inputs,budget());
        assertEquals(1.0/60,second.variables().get("seentime"),1e-6);
        owner.evaluate(4,50_000_000,inputs,budget());
        var after=owner.evaluate(5,66_666_667,inputs,budget());
        assertEquals(1,after.variables().get("allfin"));
        assertEquals(1,after.variables().get("anyfin"));
        assertEquals(1.0/30,after.variables().get("seentime"),1e-6);
    }
    @Test void pauseSuppressesTimelineAndScriptEffectsAndDoesNotReplayOnResume() {
        var library=library(obj("a",obj("loop",true,"animation_length",1,
                "timeline",obj("0.01","v.cuehit=(v.cuehit??0)+1;"),
                "sound_effects",obj("0.01","cue.sound"))));
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),
                List.of(controller("main","ctrl.set_animation('a'); return q.pause ? 4 : 2;","a")),60,42);
        owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        var paused=owner.evaluate(1,16_666_667,new SceneInputs(Map.of("pause",1.0)),budget());
        assertFalse(paused.controllers().get(0).contributing());
        // PAUSE suppresses timeline cues and instructions while advancing playback time past 0.01s.
        assertFalse(paused.variables().containsKey("cuehit"));
        assertTrue(paused.effects().stream().noneMatch(e->e.resource().equals("cue.sound")));
        var resumed=owner.evaluate(2,33_333_334,new SceneInputs(Map.of()),budget());
        assertTrue(resumed.controllers().get(0).contributing());
        assertFalse(resumed.variables().containsKey("cuehit"));
        assertTrue(resumed.effects().stream().noneMatch(e->e.resource().equals("cue.sound")));
    }
    @Test void ctrlResetDrainsMemberDeferredCallsBeforeClearingContext() {
        var library=library(obj("a",obj("loop",true,"animation_length",1,"timeline",obj("0","c.marker=9; ysm.defer('local',c.marker)"))));
        var hooks=new MolangHooks(List.of(),List.of(),List.of(),List.of(),List.of(MolangProgram.compile("v.drained=args[0]; v.contextatdrain=c.marker")),List.of());
        var definition=controller("main","q.reset ? ctrl.reset() : ctrl.set_animation('a'); return 2;","a");
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(definition),60,42,Map.of(),hooks);
        owner.evaluate(0,0,new SceneInputs(Map.of()),budget());
        var afterReset=owner.evaluate(1,16_666_667,new SceneInputs(Map.of("reset",1.0)),budget());
        assertEquals(9,afterReset.variables().get("drained"));
        assertEquals(9,afterReset.variables().get("contextatdrain"));
        assertFalse(afterReset.controllers().get(0).contributing());
    }
    @Test void hostDrivenCommandsAdditiveLayerSpeedAndClipSummaryWork() {
        var doc=new dev.spm.core.api.ModelDocument("test","ysm-raw-v2",
                new dev.spm.core.api.Skeleton(List.of("root"),new int[]{-1},new float[]{0,0,0}),
                List.of(),BonePose.identity(1),List.of(),List.of(),
                obj("animations",obj(
                        "walk",obj("loop",true,"animation_length",1,"bones",obj("root",obj("rotation",obj("0",List.of(0,0,0),"1",List.of(0,90,0))))),
                        "wave",obj("loop",true,"animation_length",1,"particle_effects",obj("0.5",obj("effect","minecraft:heart")),"bones",obj("root",obj("rotation",obj("0",List.of(0,0,0),"1",List.of(10,0,0))))))));
        var library=PoseAnimationLibrary.fromModel(doc,budget());
        assertTrue(library.hasClip("walk"));
        var summary=library.clipSummary("wave");
        assertEquals(CodedLoopMode.LOOP,summary.loopMode());
        assertTrue(summary.rotationBones().contains("root"));
        assertTrue(summary.hasEvents());
        var main=CodedControllerDefinition.hostDriven("main",0);
        var parallel=CodedControllerDefinition.hostDriven("parallel",0,true);
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(main,parallel),60,42);
        var cmds=Map.of(
                "main",CodedControllerCommand.play("walk",CodedLoopMode.LOOP,0,2.0),
                "parallel",CodedControllerCommand.play("wave",CodedLoopMode.LOOP,0,1.0));
        owner.evaluate(0,0,new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds),budget());
        var frame=owner.evaluate(1,500_000_000L,new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds),budget());
        assertTrue(frame.effects().stream().anyMatch(e->e.kind().equals("particle") && e.resource().equals("minecraft:heart")));
        assertTrue(Math.abs(frame.pose().rotations()[0])>0.01f);
        assertTrue(Math.abs(frame.pose().rotations()[1])>0.1f);
    }
    @Test void perlinNoiseEvaluatesDeterministicallyInMolang() {
        var p=MolangProgram.compile("ysm.perlin_noise(1.25, 2.5, 42)");
        var ctx=new MolangContext(Map.of(),Map.of(),Map.of(),budget());
        double first=p.evaluate(ctx);
        double second=p.evaluate(ctx);
        assertEquals(first,second,1e-12);
        assertTrue(Double.isFinite(first));
    }
    @Test void particleEffectForwardsLocatorAndZeroStepReusesPoseWithoutRepeatingEffects() {
        var doc=new dev.spm.core.api.ModelDocument("test","ysm-raw-v2",
                new dev.spm.core.api.Skeleton(List.of("root"),new int[]{-1},new float[]{0,0,0}),
                List.of(),BonePose.identity(1),List.of(),List.of(),
                obj("animations",obj(
                        "spark",obj("loop",true,"animation_length",1,
                                "particle_effects",obj("0.0",obj("effect","minecraft:flame","locator","hand_tip")),
                                "bones",obj("root",obj("position",List.of(0,16,0)))))));
        var library=PoseAnimationLibrary.fromModel(doc,budget());
        assertSame(library.clipSummary("spark"),library.clipSummary("spark"));
        var main=CodedControllerDefinition.hostDriven("main",0);
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(main),60,42);
        var cmds=Map.of("main",CodedControllerCommand.play("spark",CodedLoopMode.LOOP,0,1.0));
        var inputs=new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds);
        var f0=owner.evaluate(0,0,inputs,budget());
        assertEquals(1,f0.effects().size());
        var particle=f0.effects().get(0);
        assertEquals("particle",particle.kind());
        assertEquals("minecraft:flame",particle.resource());
        assertEquals(List.of(MolangValue.text("hand_tip")),particle.arguments());
        // Zero-step frame at 8ms (< 16.67ms): reuses exact pose, emits no duplicate effects.
        var f1=owner.evaluate(1,8_000_000L,inputs,budget());
        assertEquals(0L,f1.step());
        assertTrue(f1.effects().isEmpty());
        assertArrayEquals(f0.pose().translations(),f1.pose().translations());
    }
    @Test void additiveLayerAddsRotationOnlyWhileOverwritingScaleAndPosition() {
        var doc=new dev.spm.core.api.ModelDocument("test","ysm-raw-v2",
                new dev.spm.core.api.Skeleton(List.of("Wing"),new int[]{-1},new float[]{0,0,0}),
                List.of(),BonePose.identity(1),List.of(),List.of(),
                obj("animations",obj(
                        "hide",obj("loop",true,"animation_length",1,"bones",obj("Wing",obj("rotation",List.of(0,0,30),"position",List.of(0,16,0),"scale",List.of(0,0,0)))),
                        "show",obj("loop",true,"animation_length",1,"bones",obj("Wing",obj("rotation",List.of(0,0,15),"position",List.of(0,32,0),"scale",List.of(1,1,1)))))));
        var library=PoseAnimationLibrary.fromModel(doc,budget());
        var pre=CodedControllerDefinition.hostDriven("pre",0,false);
        var par=CodedControllerDefinition.hostDriven("par",0,true);
        var owner=new CodedAnimationCollection(library,BonePose.identity(1),List.of(pre,par),60,42);
        var cmds=Map.of(
                "pre",CodedControllerCommand.play("hide",CodedLoopMode.LOOP,0,1.0),
                "par",CodedControllerCommand.play("show",CodedLoopMode.LOOP,0,1.0));
        var frame=owner.evaluate(0,0,new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds),budget());
        // Rotation is additive: 30 + 15 = 45 deg
        assertEquals(Math.toRadians(45.0),frame.pose().rotations()[2],1e-5);
        // Position overwrites: 32px = 2.0m (not 1 + 2 = 3m)
        assertEquals(2.0f,frame.pose().translations()[1],1e-5);
        // Scale overwrites: 1.0 (not 0.0 * 1.0 = 0.0!)
        assertEquals(1.0f,frame.pose().scales()[0],1e-5);
        assertEquals(1.0f,frame.pose().scales()[1],1e-5);
        assertEquals(1.0f,frame.pose().scales()[2],1e-5);
    }
    @Test void hybridJsonAndCodedMembersShareVariablesPreserveBindEqualChannelsAndRespectOrder() {
        var doc=new dev.spm.core.api.ModelDocument("test","ysm-raw-v2",
                new dev.spm.core.api.Skeleton(List.of("Wing","Leg"),new int[]{-1,-1},new float[]{0,0,0,0,0,0}),
                List.of(),BonePose.identity(2),List.of(),List.of(),
                obj("animations",obj(
                        "hide",obj("loop",true,"animation_length",1,"bones",obj("Wing",obj("scale",List.of(0,0,0)),"Leg",obj("position",List.of(0,16,0)))),
                        "hide_wing",obj("loop",true,"animation_length",1,"bones",obj("Wing",obj("scale",List.of(0,0,0)))),
                        "unfold",obj("loop",false,"animation_length",0.05,"bones",obj("Wing",obj("scale",List.of(1,1,1)))),
                        "walk_fwd",obj("loop",true,"animation_length",1,"bones",obj("Leg",obj("position",List.of(0,0,0)))),
                        "walk_bwd",obj("loop",true,"animation_length",1,"bones",obj("Leg",obj("position",List.of(0,-16,0)))),
                        "parallel_writer",obj("loop",true,"animation_length",0.01,"timeline",obj("0","v.dir = q.dir;"),
                                "bones",obj("Wing",obj("scale",List.of("q.has_elytra ? 1 : 0","q.has_elytra ? 1 : 0","q.has_elytra ? 1 : 0")))))));
        var library=PoseAnimationLibrary.fromModel(doc,budget());
        var walkJson=PoseControllerDefinition.decode(obj("animation_controllers",obj("walk_ctrl",obj(
                "initial_state","default",
                "states",obj(
                        "default",obj("transitions",List.of(obj("fwd","v.dir > -0.1"),obj("bwd","v.dir < -0.1"))),
                        "fwd",obj("animations",List.of("walk_fwd"),"transitions",List.of(obj("default","v.dir < -0.1"))),
                        "bwd",obj("animations",List.of("walk_bwd"),"transitions",List.of(obj("default","v.dir > -0.1"))))))),
                "walk_ctrl",library,budget());
        var armorJson=PoseControllerDefinition.decode(obj("animation_controllers",obj("armor_ctrl",obj(
                "initial_state","off",
                "states",obj(
                        "off",obj("animations",List.of("hide_wing"),"transitions",List.of(obj("unfold","q.has_elytra"))),
                        "unfold",obj("animations",List.of("unfold"),"transitions",List.of(obj("idle","q.all_animations_finished"))),
                        "idle",obj("transitions",List.of(obj("off","!q.has_elytra"))))))),
                "armor_ctrl",library,budget());
        var slots=List.of(
                CodedControllerDefinition.hostDriven("pre_hide",0,false),
                CodedControllerDefinition.hostDriven("walk_ctrl",0,false,walkJson),
                CodedControllerDefinition.hostDriven("parallel_writer",0,true),
                CodedControllerDefinition.hostDriven("armor_ctrl",0,false,armorJson));
        var owner=new CodedAnimationCollection(library,BonePose.identity(2),slots,60,42);
        var cmds=Map.of(
                "pre_hide",CodedControllerCommand.play("hide",CodedLoopMode.LOOP,0,1.0),
                "parallel_writer",CodedControllerCommand.play("parallel_writer",CodedLoopMode.LOOP,0,1.0));
        // Step 0: walk_ctrl traverses empty initial state -> fwd (Leg pos=[0,0,0] == bind, NOT dropped!), armor_ctrl initializes in 'off'.
        var f0=owner.evaluate(0,0,new SceneInputs(Map.of("dir",1.0,"has_elytra",1.0),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds),budget());
        assertEquals(0.0f,f0.pose().translations()[4],1e-5); // walk_fwd Leg pos=[0,0,0] overrides pre_hide's +1.0m!
        // Step 1: armor_ctrl transitions off -> unfold (Wing scale=[1,1,1] == bind, NOT dropped!), parallel_writer writes v.dir=-1.
        var f1=owner.evaluate(1,16_666_667L,new SceneInputs(Map.of("dir",-1.0,"has_elytra",1.0),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds),budget());
        assertEquals("unfold",f1.controllers().get(3).selectedClip());
        assertEquals(1.0f,f1.pose().scales()[0],1e-5); // Wing scale=[1,1,1] NOT dropped by bind-pose equality!
        // Step 2: walk_ctrl sees shared v.dir=-1 written by parallel_writer and transitions fwd -> default -> bwd!
        var f2=owner.evaluate(2,33_333_334L,new SceneInputs(Map.of("dir",-1.0,"has_elytra",1.0),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds),budget());
        assertEquals(-1.0f,f2.pose().translations()[4],1e-5); // walk_bwd Leg pos=-16px=-1.0m
        // After unfold finishes (0.05s = 3 steps after step 1 -> step 4), armor_ctrl enters idle (empty) and parallel_writer keeps Wing scale=1.0!
        var f4=owner.evaluate(3,66_666_667L,new SceneInputs(Map.of("dir",-1.0,"has_elytra",1.0),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds),budget());
        assertEquals("idle",f4.controllers().get(3).selectedClip());
        assertEquals(1.0f,f4.pose().scales()[0],1e-5);
    }
    @Test void shortLoopingClipExecutesTimelineOncePerStepAndPhysicsScopesSecondOrderPerBone() {
        var doc=new dev.spm.core.api.ModelDocument("test","ysm-raw-v2",
                new dev.spm.core.api.Skeleton(List.of("Left","Right"),new int[]{-1,-1},new float[]{0,0,0,0,0,0}),
                List.of(),BonePose.identity(2),List.of(),List.of(),
                obj("animations",obj(
                        "tick_script",obj("loop",true,"animation_length",0.01,"timeline",obj("0","v.ticks=(v.ticks??0)+1; v.fast=ysm.first_order('f',10,0.005);"),
                                "bones",obj(
                                        "Left",obj("rotation",List.of(0,0,"ysm.second_order('shared', 30, 2, 0.8, 0)")),
                                        "Right",obj("rotation",List.of(0,0,"ysm.second_order('shared', -30, 2, 0.8, 0)")))))));
        var library=PoseAnimationLibrary.fromModel(doc,budget());
        var owner=new CodedAnimationCollection(library,BonePose.identity(2),
                List.of(CodedControllerDefinition.hostDriven("p0",0,false)),60,42);
        var cmds=Map.of("p0",CodedControllerCommand.play("tick_script",CodedLoopMode.LOOP,0,1.0));
        var inputs=new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),cmds);
        CodedPoseFrame last=null;
        for (int i=0;i<=10;i++) {
            last=owner.evaluate(i,Math.round(i*(1_000_000_000.0/60.0)),inputs,budget());
        }
        // 11 pulses (step 0..10) -> exactly 11 executions of 0.01s timeline, never 17-18 bursts!
        assertEquals(11.0,last.variables().get("ticks"),1e-9);
        // FirstOrder with response=0.005 < 1/60 must clamp to input (10.0) instead of oscillating negatively!
        assertEquals(10.0,last.variables().get("fast"),1e-6);
        // Per-bone second_order filters on 'shared' produce opposite symmetric rotations!
        assertTrue(last.pose().rotations()[2] > 0.05f, "Left should be positive: " + last.pose().rotations()[2]);
        assertEquals(-last.pose().rotations()[2], last.pose().rotations()[5], 1e-5);
    }
    @Test void multiStepCatchUpAppliesOneShotReloadAndResetOnlyOnce() {
        var doc = new dev.spm.core.api.ModelDocument("test", "ysm-raw-v2",
                new dev.spm.core.api.Skeleton(List.of("root"), new int[]{-1}, new float[]{0, 0, 0}),
                List.of(), BonePose.identity(1), List.of(), List.of(),
                obj("animations", obj(
                        "swing_sword", obj("loop", false, "animation_length", 0.5,
                                "timeline", obj("0", "v.swing_count=(v.swing_count??0)+1; v.swing=1;")),
                        "a1", obj("loop", false, "animation_length", 0.5),
                        "a2", obj("loop", false, "animation_length", 0.5),
                        "a3", obj("loop", false, "animation_length", 0.5))));
        var library = PoseAnimationLibrary.fromModel(doc, budget());
        var comboCtrl = PoseControllerDefinition.decode(obj("animation_controllers", obj("combo", obj(
                "initial_state", "idle",
                "states", obj(
                        "idle", obj("transitions", List.of(obj("a1", "v.swing == 1"))),
                        "a1", obj("animations", List.of("a1"), "on_entry", List.of("v.swing=0;"),
                                "transitions", List.of(obj("a2", "v.swing == 1"))),
                        "a2", obj("animations", List.of("a2"), "on_entry", List.of("v.swing=0;"),
                                "transitions", List.of(obj("a3", "v.swing == 1"))),
                        "a3", obj("animations", List.of("a3"), "on_entry", List.of("v.swing=0;")))))),
                "combo", library, budget());
        var owner = new CodedAnimationCollection(library, BonePose.identity(1),
                List.of(
                        CodedControllerDefinition.hostDriven("swing", 0, false),
                        CodedControllerDefinition.hostDriven("combo", 0, false, comboCtrl)),
                60, 42);
        // Initial idle frame
        owner.evaluate(0, 0, new SceneInputs(Map.of()), budget());
        // Click 1 arrives on a 3-step catch-up frame (50ms = 3 steps at 60Hz) with reload=true
        var clickCmd = Map.of("swing", new CodedControllerCommand(
                CodedPlayDecision.CONTINUE, "swing_sword", CodedLoopMode.PLAY_ONCE, 0, 1.0, true, true));
        var afterClick1 = owner.evaluate(1, 50_000_000L,
                new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), clickCmd),
                budget());
        assertEquals(1.0, afterClick1.variables().get("swing_count"), 1e-9);
        assertEquals("a1", afterClick1.controllers().get(1).selectedClip());
        // Click 2 arrives on another 3-step catch-up frame
        var afterClick2 = owner.evaluate(2, 100_000_000L,
                new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), clickCmd),
                budget());
        assertEquals(2.0, afterClick2.variables().get("swing_count"), 1e-9);
        assertEquals("a2", afterClick2.controllers().get(1).selectedClip());
    }
    @Test void zeroAllocIdentifierValidationMatchesGrammar() {
        var bindings = new MolangBindings(Map.of("YSM.Bone_Pivot_Abs", MolangValue.number(1.0)), Map.of());
        assertEquals(1.0, bindings.value("ysm.bone_pivot_abs").number(), 1e-9);
        assertThrows(IllegalArgumentException.class, () -> new MolangBindings(Map.of("nodot", MolangValue.number(1.0)), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new MolangBindings(Map.of("1bad.key", MolangValue.number(1.0)), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new MolangBindings(Map.of("ysm.", MolangValue.number(1.0)), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new MolangBindings(Map.of("ysm..a", MolangValue.number(1.0)), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new MolangBindings(Map.of("ysm.bad-key", MolangValue.number(1.0)), Map.of()));
        assertDoesNotThrow(() -> MolangProgram.compile("(v.obj).field_1"));
        assertThrows(MolangException.class, () -> MolangProgram.compile("(v.obj).123"));
    }
    /**
     * Real exports carry blank clip slots, blank transition targets and {"effect": ""} entries as
     * "nothing here" placeholders. Rejecting any of them used to discard the whole controller —
     * e.g. an authored 58-state controller vanished because one state held an empty sound entry.
     */
    @Test void blankAuthoredPlaceholdersSkipTheEdgeInsteadOfDroppingTheController() {
        var lib = library(obj(
                "a", obj("loop", true, "animation_length", 1),
                "b", obj("loop", true, "animation_length", 1)));
        var json = obj("animation_controllers", obj("combo", obj(
                "initial_state", "idle",
                "states", obj(
                        "idle", obj(
                                "animations", List.of("a", "", "b"),
                                "sound_effects", List.of(obj("effect", ""), "real.sound"),
                                "transitions", List.of(obj("", "v.x == 1"), obj("run", "v.x == 2"))),
                        "run", obj("animations", List.of("b"), "sound_effects", List.of(""))))));
        var decoded = PoseControllerDefinition.decode(json, "combo", lib, budget());
        assertEquals(2, decoded.graph.states().size());
        assertEquals(2, decoded.graph.states().get("idle").animations().size());
        assertEquals(List.of("real.sound"), decoded.sounds.get("idle"));
        assertEquals(1, decoded.graph.states().get("idle").transitions().size());
        assertEquals("run", decoded.graph.states().get("idle").transitions().get(0).target());
        assertTrue(decoded.sounds.get("run").isEmpty());
    }
    @Test void jsonBlendTransitionDoesNotPopLowerLayerHiddenPropsWhenOnlyOneStateDrivesScale() {
        var lib = library(obj(
                "hide_props", obj("loop", true, "animation_length", 1, "bones", obj("root", obj("scale", List.of(0, 0, 0)))),
                "idle_pose", obj("loop", true, "animation_length", 1, "bones", obj("root", obj("scale", List.of(0, 0, 0)))),
                "walk_pose", obj("loop", true, "animation_length", 1)));
        var json = obj("animation_controllers", obj("post_main", obj(
                "initial_state", "walk",
                "states", obj(
                        "walk", obj("animations", List.of("walk_pose"), "blend_transition", 0.1,
                                "transitions", List.of(obj("idle", "q.walk == 0"))),
                        "idle", obj("animations", List.of("idle_pose"), "blend_transition", 0.1,
                                "transitions", List.of(obj("walk", "q.walk != 0")))))));
        var decoded = PoseControllerDefinition.decode(json, "post_main", lib, budget());
        var defs = List.of(
                CodedControllerDefinition.hostDriven("pre_parallel_2", 0, false),
                CodedControllerDefinition.hostDriven("player.post_main", 0, false, decoded));
        var owner = new CodedAnimationCollection(lib, BonePose.identity(1), defs, 60, 42);
        var cmds = Map.of("pre_parallel_2", CodedControllerCommand.play("hide_props", CodedLoopMode.LOOP, 0, 1.0));
        // Walk -> Idle (only target drives root.scale=0), then Idle -> Walk (only source drives root.scale=0).
        // Lower layer pre_parallel_2 hides root at scale=0; root must stay 0.0 on EVERY step without popping to 1.0!
        for (int step = 0; step < 30; step++) {
            double walk = (step < 5 || step >= 15) ? 1.0 : 0.0;
            var frame = owner.evaluate(step, Math.round(step * (1_000_000_000.0 / 60.0)),
                    new SceneInputs(Map.of("walk", walk), new MolangBindings(Map.of(), Map.of()), true,
                            SceneInputs.SyncMode.HOST, Map.of(), cmds),
                    budget());
            assertEquals(0.0f, frame.pose().scales()[0], 1e-6f, "Hidden prop popped at step " + step);
        }
    }
    @Test void layeredJsonControllerExitsLoopingStateWhenFirstCycleFinishes() {
        var lib = library(obj("mine", obj("loop", true, "animation_length", 0.5,
                "bones", obj("root", obj("position", List.of(0, 16, 0))))));
        var json = obj("animation_controllers", obj("post_swing", obj(
                "initial_state", "default",
                "states", obj(
                        "default", obj("transitions", List.of(obj("mining", "q.swing"))),
                        "mining", obj("animations", List.of("mine"),
                                "transitions", List.of(obj("default", "!q.swing && q.all_animations_finished")))))));
        var decoded = PoseControllerDefinition.decode(json, "post_swing", lib, budget());
        var owner = new CodedAnimationCollection(lib, BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("player.post_swing", 0, false, decoded)), 60, 42);
        var f0 = owner.evaluate(0, 0L, new SceneInputs(Map.of("swing", 0.0)), budget());
        assertEquals("default", f0.controllers().get(0).selectedClip());
        var f1 = owner.evaluate(1, 16_666_667L, new SceneInputs(Map.of("swing", 1.0)), budget());
        assertEquals("mining", f1.controllers().get(0).selectedClip());
        assertEquals(1.0f, f1.pose().translations()[1], 1e-6f);
        var fMid = owner.evaluate(2, 250_000_000L, new SceneInputs(Map.of("swing", 0.0)), budget());
        assertEquals("mining", fMid.controllers().get(0).selectedClip());
        var fDone = owner.evaluate(3, 533_333_334L, new SceneInputs(Map.of("swing", 0.0)), budget());
        assertEquals("default", fDone.controllers().get(0).selectedClip());
        var fSettled = owner.evaluate(4, 700_000_000L, new SceneInputs(Map.of("swing", 0.0)), budget());
        assertEquals("default", fSettled.controllers().get(0).selectedClip());
        assertEquals(0.0f, fSettled.pose().translations()[1], 1e-6f);
    }

    @Test void publishedPosesSurviveRepeatedCatchUpAndReset() {
        var owner=owner(controller("main","ctrl.set_animation('a'); return ctrl.state_continue;","b"));
        var input=new SceneInputs(Map.of());
        var first=owner.evaluate(0,0,input,budget()).pose();
        for(int i=1;i<=20;i++) {
            var next=owner.evaluate(i, i*50_000_000L,input,budget()).pose();
            assertEquals(1,next.translations()[1]);
        }
        owner.reset();
        assertEquals(1,first.translations()[1]);
        assertEquals(1,owner.evaluate(0,0,input,budget()).pose().translations()[1]);
    }
}
