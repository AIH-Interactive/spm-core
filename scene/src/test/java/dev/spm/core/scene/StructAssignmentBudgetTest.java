package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Regressions for O(1) struct variable assignment, dotted-key shadowing, positional function
 * arguments, and scoped budget leasing.
 */
final class StructAssignmentBudgetTest {

    @Test void assigningStructsWithManyUnrelatedVariablesStaysO1InBudget() {
        Map<String, MolangValue> initial = new HashMap<>(4096);
        for (int i = 0; i < 2000; i++) {
            initial.put("u" + i, MolangValue.number(i));
        }
        MolangValue vec = MolangValue.struct(Map.of(
                "x", MolangValue.number(1.0),
                "y", MolangValue.number(2.0),
                "z", MolangValue.number(3.0)));
        MolangBindings bindings = new MolangBindings(Map.of("query.vec", vec), Map.of());
        // Old O(N) code needed 500 * 2000 = 1,000,000 steps just for the keySet scan.
        ScriptBudget budget = new ScriptBudget(25_000, 128, new CancellationToken());
        MolangContext ctx = new MolangContext(new SceneInputs(Map.of(), bindings), initial, Map.of(), budget);

        double sum = MolangProgram.compile("v.sum = 0; loop(500, { v.pos = q.vec; v.sum = v.sum + v.pos.y; }); return v.sum;")
                .evaluate(ctx);
        assertEquals(1000.0, sum, 1e-9);
        assertTrue(budget.remainingSteps() > 10_000,
                "Expected O(1) struct assignment, remaining=" + budget.remainingSteps());
    }

    @Test void structAssignmentClearsShadowedFlatDottedKeysAndPreservesUnrelatedOnes() {
        MolangValue vec = MolangValue.struct(Map.of("x", MolangValue.number(5.0)));
        MolangBindings bindings = new MolangBindings(Map.of("query.vec", vec), Map.of());
        ScriptBudget budget = new ScriptBudget(10_000, 128, new CancellationToken());
        Map<String, MolangValue> initial = Map.of(
                "a.b", MolangValue.number(1.0),
                "a.b.c", MolangValue.number(2.0),
                "other.x", MolangValue.number(9.0));
        MolangContext ctx = new MolangContext(new SceneInputs(Map.of(), bindings), initial, Map.of(), budget);

        assertEquals(5.0, MolangProgram.compile("v.a = q.vec; return v.a.x;").evaluate(ctx));
        assertSame(MolangValue.missing(), MolangProgram.compile("v.a.b").evaluateValue(ctx));
        assertSame(MolangValue.missing(), MolangProgram.compile("v.a.b.c").evaluateValue(ctx));
        assertEquals(9.0, MolangProgram.compile("v.other.x").evaluate(ctx));

        // Mutate existing & new fields on SmallFieldMap-backed struct
        assertEquals(15.0, MolangProgram.compile("v.a.x = 7; v.a.y = 8; return v.a.x + (v.a).y;").evaluate(ctx));
        // Remove field with absent value
        assertEquals(99.0, MolangProgram.compile("v.a.x = q.absent; return (v.a).x ?? 99;").evaluate(ctx));
        assertEquals(8.0, MolangProgram.compile("v.a.y").evaluate(ctx));

        // Replace struct with scalar, write flat dotted key, then overwrite with struct again
        assertEquals(3.0, MolangProgram.compile("v.a = 42; v.a.z = 3; return v.a.z;").evaluate(ctx));
        assertEquals(5.0, MolangProgram.compile("v.a = q.vec; return v.a.x;").evaluate(ctx));
        assertSame(MolangValue.missing(), MolangProgram.compile("v.a.z").evaluateValue(ctx));
    }

    @Test void positionalFunctionArgsAndTempStructsWorkAcrossNestedCalls() {
        MolangValue vec = MolangValue.struct(Map.of("x", MolangValue.number(3.0), "y", MolangValue.number(4.0)));
        MolangBindings bindings = new MolangBindings(Map.of("query.vec", vec), Map.of());
        MolangProgram inner = MolangProgram.compile("t.q = args[0]; t.q.x = t.q.x + args[1]; return t.q.x + c.arg0.y;");
        MolangProgram outer = MolangProgram.compile("return fn.inner(args[0], 10) + c.arg1;");
        ScriptBudget budget = new ScriptBudget(10_000, 128, new CancellationToken());
        MolangContext ctx = new MolangContext(
                new SceneInputs(Map.of(), bindings),
                Map.of(),
                Map.of("inner", inner, "outer", outer),
                budget);

        assertEquals(22.0, MolangProgram.compile("fn.outer(q.vec, 5)").evaluate(ctx));
    }

    @Test void scopedBudgetLeaseReturnsExactRemainingSteps() {
        ScriptBudget budget = new ScriptBudget(100, 128, new CancellationToken());
        MolangContext ctx = new MolangContext(Map.of(), Map.of(), Map.of(), budget);
        assertEquals(3.0, MolangProgram.compile("1+2").evaluate(ctx));
        // sequence + '+' + '1' + '2' = 4 exact steps
        assertEquals(96L, budget.remainingSteps());

        // Tight budget across nested function call does not falsely exhaust while lease holds steps
        ScriptBudget tight = new ScriptBudget(10, 128, new CancellationToken());
        MolangProgram id = MolangProgram.compile("args[0]");
        MolangContext tightCtx = new MolangContext(Map.of(), Map.of(), Map.of("id", id), tight);
        assertEquals(7.0, MolangProgram.compile("fn.id(7)").evaluate(tightCtx));
        assertTrue(tight.remainingSteps() >= 0 && tight.remainingSteps() < 10);
    }
}
