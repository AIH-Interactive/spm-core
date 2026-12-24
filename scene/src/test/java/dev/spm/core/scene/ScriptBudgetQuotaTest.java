package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.Skeleton;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonBoolean;
import dev.spm.core.api.ModelDocument.JsonNumber;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScriptBudgetQuotaTest {
    @Test void directChargesStopAtProgramQuotaWhileTheFrameMeterKeepsItsRemainder() {
        var budget=new ScriptBudget(1000,128,new CancellationToken());
        budget.step();
        budget.beginProgramQuota(10);
        for(int i=0;i<10;i++) budget.step();
        var failure=assertThrows(MolangException.class,budget::step);
        assertEquals(MolangException.Reason.STEPS,failure.reason());
        assertTrue(budget.programQuotaExhausted());
        assertEquals(989,budget.remainingSteps());
        budget.endProgramQuota();
        assertFalse(budget.programQuotaExhausted());
        budget.steps(5);
        assertEquals(984,budget.remainingSteps());
    }

    @Test void bytecodeBulkLeasesAreChargedToTheQuotaAndTheOuterMeterSurvives() {
        var meter=new ScriptBudget(10000,128,new CancellationToken());
        meter.beginProgramQuota(20);
        var program=MolangProgram.compile("v.x = 0; loop(500, { v.x = v.x + 1; }); return v.x;");
        var context=new MolangContext(Map.of("life_time",0.0),Map.of(),Map.of(),meter);
        var failure=assertThrows(MolangException.class,()->program.evaluateValue(context));
        assertEquals(MolangException.Reason.STEPS,failure.reason());
        assertTrue(meter.programQuotaExhausted(),"the fast leased VM path must not bypass the per-program ceiling");
        meter.endProgramQuota();
        assertFalse(meter.programQuotaExhausted());
        assertTrue(meter.remainingSteps()>9000,"unused aggregate allowance stays available to sibling programs");
        var healthy=new MolangContext(Map.of("life_time",0.0),Map.of(),Map.of(),meter);
        assertEquals(500.0,program.evaluateValue(healthy).number(),0.0);
    }

    @Test void aggregateExhaustionIsNotMisclassifiedAsAProgramQuotaFailure() {
        var meter=new ScriptBudget(3,128,new CancellationToken());
        meter.beginProgramQuota(100);
        for(int i=0;i<3;i++) meter.step();
        var failure=assertThrows(MolangException.class,meter::step);
        assertEquals(MolangException.Reason.STEPS,failure.reason());
        assertFalse(meter.programQuotaExhausted());
        meter.endProgramQuota();
        assertEquals(0,meter.remainingSteps());
    }

    @Test void endLeaseRefundsUnusedStepsToProgramQuota() {
        var meter=new ScriptBudget(4_000_000,128,new CancellationToken());
        var program=MolangProgram.compile("q.x + 1");
        var context=new MolangContext(Map.of("x",2.0),Map.of(),Map.of(),meter);
        meter.beginProgramQuota(2_000_000);
        try {
            // Each evaluation uses a handful of steps; without refunding unused lease chunks to
            // QUOTA_REMAINING_SLOT, 2500 calls leak ~2047 * 2500 > 5M steps and blow the 2M quota.
            for (int i=0;i<2500;i++) {
                assertEquals(3.0,program.evaluate(context),0.0);
            }
            assertFalse(meter.programQuotaExhausted());
        } finally {
            meter.endProgramQuota();
        }
        assertTrue(meter.remainingSteps()>3_900_000,"actual steps should stay tiny: remaining="+meter.remainingSteps());
    }

    @Test void nestedLeasesDeferQuotaRefundAndExhaustedQuotaIsNotResurrected() {
        var meter=new ScriptBudget(4_000_000,128,new CancellationToken());
        int[] depth=meter.depthState();
        meter.beginProgramQuota(3_000);
        try {
            meter.beginLease(depth);
            try {
                meter.stepFast(depth); // leases 2048, consumes 1 -> 2047 unused, 952 quota remaining
                meter.beginLease(depth);
                try {
                    meter.stepFast(depth); // consumes 1 from active lease -> 2046 unused
                } finally {
                    meter.endLease(depth); // inner exit must keep lease held
                }
                assertEquals(2046,depth[ScriptBudget.LEASE_SLOT]);
            } finally {
                meter.endLease(depth); // outer exit returns 2046 to remaining AND quota
            }
            assertEquals(0,depth[ScriptBudget.LEASE_SLOT]);
            assertEquals(3_999_998,meter.remainingSteps());
            // Spend 2998 more -> exactly 0 left (original quota was 3000, 2 consumed)
            meter.steps(2_998);
            var failure=assertThrows(MolangException.class,meter::step);
            assertEquals(MolangException.Reason.STEPS,failure.reason());
            assertTrue(meter.programQuotaExhausted());
            // Exhausted quota must never be resurrected even if a lease unwinds afterward
            meter.beginLease(depth);
            meter.endLease(depth);
            assertTrue(meter.programQuotaExhausted());
        } finally {
            meter.endProgramQuota();
        }
    }

    @Test void sampleIdentityWithManyBoneExpressionsDoesNotLeakProgramQuota() {
        int boneCount=400; // 400 bones * 3 scale expressions = 1200 expression evaluations
        List<String> names=new ArrayList<>(boneCount);
        int[] parents=new int[boneCount];
        var bonesJson=new LinkedHashMap<String,JsonValue>();
        for (int i=0;i<boneCount;i++) {
            String name="b"+i;
            names.add(name);
            parents[i]=-1;
            var scaleExpr=new JsonArray(List.of(
                    new JsonString("q.hide ? 0 : 1"),
                    new JsonString("q.hide ? 0 : 1"),
                    new JsonString("q.hide ? 0 : 1")));
            bonesJson.put(name,new JsonObject(Map.of("scale",scaleExpr)));
        }
        var clipJson=new LinkedHashMap<String,JsonValue>();
        clipJson.put("animation_length",new JsonNumber(1.0));
        clipJson.put("loop",new JsonBoolean(true));
        clipJson.put("bones",new JsonObject(bonesJson));
        var source=new JsonObject(Map.of("animations",new JsonObject(Map.of("parallel1",new JsonObject(clipJson)))));
        var skeleton=new Skeleton(names,parents,new float[boneCount*3]);
        var library=PoseAnimationLibrary.decode(source,skeleton,new ScriptBudget(4_000_000,128,new CancellationToken()));
        var clip=library.clip("parallel1");

        var meter=new ScriptBudget(4_000_000,128,new CancellationToken());
        var context=new MolangContext(Map.of("hide",1.0),Map.of(),Map.of(),meter);
        meter.beginProgramQuota(2_000_000);
        PoseAnimationLibrary.Sample sample;
        try {
            sample=library.sampleIdentity(clip,0.0,context,true);
            assertFalse(meter.programQuotaExhausted());
        } finally {
            meter.endProgramQuota();
        }
        long used=4_000_000-meter.remainingSteps();
        assertTrue(used<100_000,"sampleIdentity should not leak lease chunks: usedSteps="+used);
        float[] scales=sample.scales();
        for (int i=0;i<boneCount*3;i++) {
            assertEquals(0.0f,scales[i],0.0f);
        }
    }
}
