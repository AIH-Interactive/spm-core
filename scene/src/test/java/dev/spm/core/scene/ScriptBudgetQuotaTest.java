package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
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
}
