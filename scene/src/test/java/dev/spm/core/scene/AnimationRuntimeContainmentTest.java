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

/**
 * Synthetic regression coverage for the spm-core C5 Phase2 runtime contract: a failed frame
 * advances its clock and recovers, a runaway program is contained by its own quota, and only
 * statically pure measured-cost simulations are rate limited.
 */
class AnimationRuntimeContainmentTest {
    private static final long STEP_NS = 16_666_667L;

    @AfterEach void restoreTimelinePolicy() { TimelineBudget.reset(); }

    private static SceneInputs inputs(Map<String,CodedControllerCommand> commands) {
        return new SceneInputs(Map.of(),MolangBindings.empty(),true,SceneInputs.SyncMode.HOST,Map.of(),commands);
    }

    @Test void catchUpBudgetFailureReanchorsToNowAndTheNextFrameRecovers() {
        var lib=library(obj("idle",obj("loop",true,"animation_length",1.0)));
        // One loop pass is deliberately sized just below the frame allowance, so a 12-step catch-up
        // exceeds 4M in aggregate. This is the synthetic analogue of 12 x ~335k on first entry.
        var heavy=MolangProgram.compile("loop(100000, { v.h = (v.h ?? 0) + 1; });");
        var hooks=new MolangHooks(List.of(),List.of(),List.of(heavy),List.of(),List.of(),List.of());
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("main",0)),12,42,Map.of(),hooks);
        var input=inputs(Map.of());
        long before=4_000_000L;
        var baseline=owner.evaluate(0,0,input,new ScriptBudget(before,128,new CancellationToken()));
        assertEquals(0.0,baseline.step());
        long perStep=owner.lastCost().totalChargedSteps();
        assertTrue(perStep>0 && perStep<before,"synthetic one-step work must fit the frame: "+perStep);

        long stallNanos=12*STEP_NS;
        var failed=owner.evaluate(1,stallNanos,input,new ScriptBudget(before,128,new CancellationToken()));
        assertEquals(12.0,failed.step(),"the clock commits the dropped catch-up target");
        assertTrue(owner.lastCost().degraded());
        assertEquals(12.0,owner.lastCost().advanceSteps(),"diagnostic advance is the clock target, not completed work");
        assertTrue(owner.lastCost().totalChargedSteps()<=before);
        assertEquals(100000.0,failed.variables().get("h"),"partial hook writes are not published");
        assertTrue(failed.effects().isEmpty());
        assertEquals(1,owner.degradedFrames());

        var recovered=owner.evaluate(2,stallNanos+STEP_NS,input,new ScriptBudget(before,128,new CancellationToken()));
        assertEquals(13.0,recovered.step());
        assertEquals(200000.0,recovered.variables().get("h"));
        assertFalse(owner.lastCost().degraded(),"a single step on the next frame succeeds");
        assertTrue(owner.lastCost().totalChargedSteps()<before/2);
        assertEquals(1,owner.degradedFrames());
    }

    @Test void overweightControllerIsIsolatedByItsOwnQuotaAndHealthyLayerKeepsUpdating() {
        var lib=library(obj(
                "heavy",obj("loop",true,"animation_length",0.01,"timeline",obj("0",List.of("loop(500000, { v.acc = (v.acc ?? 0) + 1; });"))),
                "light",obj("loop",true,"animation_length",0.01,"timeline",obj("0",List.of("v.light = (v.light ?? 0) + 1;")))));
        var defs=List.of(CodedControllerDefinition.hostDriven("heavy",0),CodedControllerDefinition.hostDriven("light",0));
        var owner=new CodedAnimationCollection(lib,BonePose.identity(1),defs,12,7);
        var commands=Map.of(
                "heavy",CodedControllerCommand.play("heavy",CodedLoopMode.LOOP,0,1.0),
                "light",CodedControllerCommand.play("light",CodedLoopMode.LOOP,0,1.0));
        var input=inputs(commands);
        CodedPoseFrame first=null,second=null,third=null;
        first=owner.evaluate(0,0,input,new ScriptBudget(4_000_000,128,new CancellationToken()));
        var firstCost=owner.lastCost();
        var heavy=firstCost.controllers().get(0);
        var light=firstCost.controllers().get(1);
        assertEquals("heavy",heavy.programId());
        assertTrue(heavy.degraded(),"the heavy program exceeds its own half-frame quota");
        assertTrue(heavy.chargedSteps()>1_500_000 && heavy.chargedSteps()<=2_000_000+64,
                "quota stops near half the 4M meter: "+heavy.chargedSteps());
        assertTrue(light.chargedSteps()>0 && !light.degraded());
        assertEquals(1.0,first.variables().get("light"),"vars="+first.variables()+" controllers="+firstCost.controllers()+" timelines="+firstCost.timelines());
        assertNull(first.variables().get("acc"),"the failed program's variable writes are rolled back");
        assertTrue(first.effects().isEmpty());

        second=owner.evaluate(1,STEP_NS,input,new ScriptBudget(4_000_000,128,new CancellationToken()));
        var secondHeavy=owner.lastCost().controllers().get(0);
        assertEquals(1,secondHeavy.skipped(),"the degraded program cools down instead of burning every frame");
        assertFalse(secondHeavy.degraded());
        assertEquals(2.0,second.variables().get("light"));

        third=owner.evaluate(2,2*STEP_NS,input,new ScriptBudget(4_000_000,128,new CancellationToken()));
        var thirdHeavy=owner.lastCost().controllers().get(0);
        assertTrue(thirdHeavy.degraded(),"after cooldown the program is probed again and contained again");
        assertEquals(3.0,third.variables().get("light"),"the healthy layer updates on every frame");
        assertEquals(0,owner.degradedFrames(),"the whole frame still commits while the bad controller is contained");
        assertEquals(2,owner.controllerFailures(),"controller-level containment is counted separately from whole-frame loss");
    }

}
