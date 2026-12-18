package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.CancellationToken;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.library;
import static dev.spm.core.scene.PoseControllerTest.obj;
import static org.junit.jupiter.api.Assertions.*;

/** Measured-cost spreading for pure physics simulations; mixed/effect timelines keep full rate. */
class AdaptiveTimelineBudgetTest {
    private static final long STEP_NS = 16_666_667L;

    @AfterEach void restoreTimelinePolicy() { TimelineBudget.reset(); }

    private static SceneInputs inputs(String name) {
        return new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),
                Map.of(name,CodedControllerCommand.play(name,CodedLoopMode.LOOP,0,1.0)));
    }

    @Test void costDivisorOnlySpreadsProvenPurePhysics() {
        assertEquals(1,TimelineBudget.divisorForCost(1000,false,100));
        assertEquals(1,TimelineBudget.divisorForCost(1000,true,0));
        assertEquals(1,TimelineBudget.divisorForCost(100,true,100));
        assertEquals(3,TimelineBudget.divisorForCost(201,true,100));
        assertEquals(TimelineBudget.MAX_DIVISOR,TimelineBudget.divisorForCost(Long.MAX_VALUE,true,1));
    }

    @Test void purePhysicsUsesMeasuredCostDropsWholeCyclesAndNeverReplaysThem() {
        TimelineBudget.instructionsPerStep(0);
        TimelineBudget.adaptiveStepsPerStep(0);
        final long iterations=50000;
        var lib=library(obj("physics",obj("loop",true,"animation_length",0.01,
                "timeline",obj("0",List.of("loop("+iterations+", { v.acc = (v.acc ?? 0) + 1; });")))));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("physics",0)),60,42);
        var input=inputs("physics");
        owner.evaluate(0,0,input,new ScriptBudget(4_000_000,128,new CancellationToken()));
        var baseline=owner.lastCost().timelines().stream().filter(u->u.programId().equals("physics")).findFirst().orElseThrow();
        assertTrue(baseline.purePhysics());
        assertEquals(1,baseline.executions());
        long measured=baseline.lastChargedSteps();
        assertTrue(measured>10000,"the synthetic clip must really cost interpreter work: "+measured);

        TimelineBudget.adaptiveStepsPerStep(Math.max(1,measured/2));
        CodedPoseFrame last=null;
        for(int frame=1;frame<60;frame++) last=owner.evaluate(frame,frame*STEP_NS,input,
                new ScriptBudget(4_000_000,128,new CancellationToken()));
        var usage=owner.lastCost().timelines().stream().filter(u->u.programId().equals("physics")).findFirst().orElseThrow();
        assertEquals(2,usage.lastDivisor(),"measured cost over a half-cost budget asks for every second step");
        assertEquals(30,usage.executions());
        assertEquals(30,usage.skipped());
        assertNotNull(last);
        assertEquals((double)usage.executions()*iterations,last.variables().get("acc").doubleValue(),0.0,
                "each executed cycle incremented exactly once; dropped cycles were not replayed");
    }

    @Test void mixedEffectTimelineStaysFullRateUnderAdaptivePurePhysicsPolicy() {
        TimelineBudget.instructionsPerStep(0);
        TimelineBudget.adaptiveStepsPerStep(1);
        var lib=library(obj("mixed",obj("loop",true,"animation_length",0.01,
                "timeline",obj("0",List.of("v.n = (v.n ?? 0) + 1; ysm.bone_glow('root',1);")))));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("mixed",0)),60,42);
        var input=inputs("mixed");
        CodedPoseFrame last=null;
        for(int frame=0;frame<60;frame++) last=owner.evaluate(frame,frame*STEP_NS,input,
                new ScriptBudget(4_000_000,128,new CancellationToken()));
        var usage=owner.lastCost().timelines().stream().filter(u->u.programId().equals("mixed")).findFirst().orElseThrow();
        assertFalse(usage.purePhysics(),"an effect call must disqualify a timeline from automatic throttling");
        assertEquals(60,usage.executions());
        assertEquals(0,usage.skipped());
        assertEquals(1,usage.lastDivisor());
        assertNotNull(last);
        assertEquals(60.0,last.variables().get("n"));
        assertFalse(last.effects().isEmpty(),"effects remain on the full-rate path");
    }

    @Test void jsonSlotUsesTheSameMeasuredPurePhysicsPolicy() {
        TimelineBudget.instructionsPerStep(0);
        TimelineBudget.adaptiveStepsPerStep(0);
        final long iterations=30000;
        var lib=library(obj("physics",obj("loop",true,"animation_length",0.01,
                "timeline",obj("0",List.of("loop("+iterations+", { v.acc = (v.acc ?? 0) + 1; });")))));
        var graph=PoseControllerDefinition.decode(obj("animation_controllers",
                obj("controller.test",obj("states",obj("default",obj("animations",List.of("physics")))))),
                "controller.test",lib,new ScriptBudget(1_000_000,128,new CancellationToken()));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("main",0,false,graph)),60,42);
        var input=new SceneInputs(Map.of());
        owner.evaluate(0,0,input,new ScriptBudget(4_000_000,128,new CancellationToken()));
        var baseline=owner.lastCost().timelines().stream().filter(u->u.programId().equals("physics")).findFirst().orElseThrow();
        assertTrue(baseline.purePhysics());
        long measured=baseline.lastChargedSteps();
        assertTrue(measured>5000,"the JSON timeline must report real measured charge: "+measured);
        TimelineBudget.adaptiveStepsPerStep(Math.max(1,measured/2));
        CodedPoseFrame last=null;
        for(int frame=1;frame<60;frame++) last=owner.evaluate(frame,frame*STEP_NS,input,
                new ScriptBudget(4_000_000,128,new CancellationToken()));
        var usage=owner.lastCost().timelines().stream().filter(u->u.programId().equals("physics")).findFirst().orElseThrow();
        assertEquals(2,usage.lastDivisor());
        assertEquals(30,usage.executions());
        assertEquals(30,usage.skipped());
        assertEquals((double)usage.executions()*iterations,last.variables().get("acc").doubleValue(),0.0);
    }

    @Test void pureAuthorHelperFunctionsAndScalarQueriesStayPureWhileEffectHelpersStayFullRate() throws Exception {
        TimelineBudget.instructionsPerStep(0);
        TimelineBudget.adaptiveStepsPerStep(1);
        var lib=library(obj(
                "pure_fn_clip",obj("loop",true,"animation_length",0.01,
                        "timeline",obj("0",List.of("v.spd = fn.step_calc(query.ground_speed, 2.0);"))),
                "effect_fn_clip",obj("loop",true,"animation_length",0.01,
                        "timeline",obj("0",List.of("v.spd = fn.bad_helper(1);")))));
        var pureFn = MolangProgram.compile("return args[0] + args[1];");
        var badFn = MolangProgram.compile("ysm.bone_glow('root', args[0]); return args[0];");
        var defs = List.of(
                CodedControllerDefinition.hostDriven("pure_fn_clip",0),
                CodedControllerDefinition.hostDriven("effect_fn_clip",1));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),defs,60,42,
                Map.of("step_calc",pureFn,"bad_helper",badFn),MolangHooks.empty());
        var input=new SceneInputs(Map.of("ground_speed",3.0),MolangBindings.empty(),true,
                SceneInputs.SyncMode.HOST,Map.of(),Map.of(
                        "pure_fn_clip",CodedControllerCommand.play("pure_fn_clip",CodedLoopMode.LOOP,0,1.0),
                        "effect_fn_clip",CodedControllerCommand.play("effect_fn_clip",CodedLoopMode.LOOP,0,1.0)));
        for(int frame=0;frame<16;frame++) owner.evaluate(frame,frame*STEP_NS,input,
                new ScriptBudget(4_000_000,128,new CancellationToken()));
        var pureUsage=owner.lastCost().timelines().stream().filter(u->u.programId().equals("pure_fn_clip")).findFirst().orElseThrow();
        var badUsage=owner.lastCost().timelines().stream().filter(u->u.programId().equals("effect_fn_clip")).findFirst().orElseThrow();
        assertTrue(pureUsage.purePhysics(),"pure fn.* + query.* simulation must qualify for adaptive throttling");
        assertTrue(pureUsage.skipped()>0,"pure fn.* timeline should drop excess cycles under adaptive budget");
        assertFalse(badUsage.purePhysics(),"fn.* containing ysm.bone_glow must disqualify the timeline");
        assertEquals(0,badUsage.skipped(),"effect fn.* timeline must remain full-rate");
    }

    @Test void boneBoundPhysicsClipWithPositionDeltaAndYsmBindingsQualifiesAsPure() throws Exception {
        TimelineBudget.instructionsPerStep(0);
        TimelineBudget.adaptiveStepsPerStep(1);
        var lib=library(obj(
                "ribbon_clip",obj("loop",true,"animation_length",0.01,
                        "bones",obj("root",obj("rotation",List.of("v.ang ?? 0",0,0))),
                        "timeline",obj("0",List.of("v.ang = query.position_delta(1) + ysm.ground_speed;")))));
        var defs = List.of(CodedControllerDefinition.hostDriven("ribbon",0));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),defs,60,42);
        Map<MolangBindings.Call, MolangValue> calls = Map.of(new MolangBindings.Call("query.position_delta",
                List.of(MolangValue.number(1)),-1,"ribbon"),MolangValue.number(0.25));
        var input=new SceneInputs(Map.of("ysm.ground_speed",1.5),new MolangBindings(Map.of(),calls),true,
                SceneInputs.SyncMode.HOST,Map.of(),Map.of(
                        "ribbon",CodedControllerCommand.play("ribbon_clip",CodedLoopMode.LOOP,0,1.0)));
        CodedPoseFrame last = null;
        for(int frame=0;frame<16;frame++) last=owner.evaluate(frame,frame*STEP_NS,input,
                new ScriptBudget(4_000_000,128,new CancellationToken()));
        var usage=owner.lastCost().timelines().stream().filter(u->u.programId().equals("ribbon_clip")).findFirst().orElseThrow();
        assertTrue(usage.purePhysics(),"bone-bound sub-step physics clip reading ysm.* and query.position_delta must be pure");
        assertTrue(usage.skipped()>0,"pure bone-bound ribbon timeline should throttle under adaptive budget");
        assertNotNull(last);
        assertEquals(1.75,last.variables().get("ang").doubleValue(),1e-6);
    }
}
