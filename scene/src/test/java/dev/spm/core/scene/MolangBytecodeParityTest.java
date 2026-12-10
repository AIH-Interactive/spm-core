package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class MolangBytecodeParityTest {

    private static ScriptBudget budget(long steps, int depth) {
        return new ScriptBudget(steps, depth, new CancellationToken());
    }

    @Test
    void nestedFunctionsPreserveCallerTempsAndArgsWithoutAllocationDrift() {
        MolangProgram vecAdd = MolangProgram.compile("""
                t.a = args[0];
                t.b = args[1];
                t.a.x = t.a.x + t.b.x;
                t.a.y = t.a.y + t.b.y;
                t.a.z = t.a.z + t.b.z;
                return t.a;
                """);
        MolangProgram norm2 = MolangProgram.compile("""
                t.v = fn.vec_add(args[0], args[1]);
                t.len = math.sqrt(math.pow(t.v.x, 2) + math.pow(t.v.y, 2) + math.pow(t.v.z, 2));
                t.keep = c.arg0.x + t.len;
                return t.keep;
                """);
        MolangValue.StructValue v1 = MolangValue.struct(Map.of(
                "x", MolangValue.number(1.0),
                "y", MolangValue.number(2.0),
                "z", MolangValue.number(2.0)));
        MolangValue.StructValue v2 = MolangValue.struct(Map.of(
                "x", MolangValue.number(2.0),
                "y", MolangValue.number(2.0),
                "z", MolangValue.number(10.0)));
        MolangContext ctx = new MolangContext(
                new SceneInputs(Map.of()),
                Map.of("v1", v1, "v2", v2),
                Map.of("vec_add", vecAdd, "norm2", norm2),
                budget(100_000, 128));
        // v1 + v2 = (3, 4, 12), sqrt(9+16+144) = 13, c.arg0.x = 1 => 14
        MolangProgram main = MolangProgram.compile("""
                t.before = 7;
                v.out = fn.norm2(v.v1, v.v2) + t.before;
                return v.out;
                """);
        assertEquals(21.0, main.evaluate(ctx), 1e-9);
        assertEquals(21.0, ctx.variables().get("out"), 1e-9);
    }

    @Test
    void flatTempStructShadowingClearsDottedTempSlots() {
        MolangProgram p = MolangProgram.compile("""
                t.a.x = 42;
                t.a = v.s;
                return t.a.x + (t.a.y ?? 9);
                """);
        MolangValue.StructValue s = MolangValue.struct(Map.of("x", MolangValue.number(5.0)));
        MolangContext ctx = new MolangContext(
                new SceneInputs(Map.of()),
                Map.of("s", s),
                Map.of(),
                budget(10_000, 128));
        assertEquals(14.0, p.evaluate(ctx), 1e-9);
    }

    @Test
    void loopBreakContinueNestedAndReturnMatchSemantics() {
        MolangProgram p = MolangProgram.compile("""
                v.sum = 0;
                v.i = 0;
                v.loopres = loop(10, {
                    v.i = v.i + 1;
                    (v.i == 3) ? { continue; };
                    (v.i == 6) ? { 1 + { break; }; };
                    v.sum = v.sum + v.i;
                    v.i * 10;
                });
                return v.sum * 100 + v.loopres;
                """);
        MolangContext ctx = new MolangContext(Map.of(), Map.of(), Map.of(), budget(100_000, 128));
        // i=1,2,4,5 added => sum=12; break returns 0 => 1200
        assertEquals(1200.0, p.evaluate(ctx), 1e-9);
    }

    @Test
    void varStoreCopyOnWriteIsolatesFramesAndHandlesHighChurn() {
        Map<String, Double> initial = new HashMap<>();
        for (int i = 0; i < 1500; i++) {
            initial.put("var_" + i, (double) i);
        }
        VarStore base = VarStore.fromNumericMap(initial).freezeCopy();
        VarStore copyA = base.mutableCopy();
        VarStore copyB = base.mutableCopy();
        ScriptBudget b = budget(100_000, 128);

        copyA.setSimpleNumber("var_10", VarStore.mixHash("var_10"), 999.0);
        copyA.setSimpleNumber("brand_new", VarStore.mixHash("brand_new"), 77.0);
        copyA.setSimpleValue("var_20", VarStore.mixHash("var_20"), MolangValue.missing(), b);

        assertEquals(10.0, base.getSimpleNumber("var_10", VarStore.mixHash("var_10")));
        assertEquals(10.0, copyB.getSimpleNumber("var_10", VarStore.mixHash("var_10")));
        assertEquals(0.0, copyB.getSimpleNumber("brand_new", VarStore.mixHash("brand_new")));
        assertEquals(20.0, copyB.getSimpleNumber("var_20", VarStore.mixHash("var_20")));
        assertEquals(999.0, copyA.getSimpleNumber("var_10", VarStore.mixHash("var_10")));
        assertEquals(77.0, copyA.getSimpleNumber("brand_new", VarStore.mixHash("brand_new")));
        assertEquals(MolangValue.Missing.INSTANCE, copyA.getSimpleValue("var_20", VarStore.mixHash("var_20")));
        assertEquals(1500, copyA.size());
        assertEquals(1500, base.size());
    }

    @Test
    void tightDepthLimitFallsBackToAstWithExactDepthErrorAndCleanActiveDepth() {
        MolangProgram deep = MolangProgram.compile("((((1 + 2) + 3) + 4) + 5)");
        ScriptBudget tight = budget(1000, 3);
        MolangContext ctx = new MolangContext(Map.of(), Map.of(), Map.of(), tight);
        MolangException ex = assertThrows(MolangException.class, () -> deep.evaluate(ctx));
        assertEquals(MolangException.Reason.DEPTH, ex.reason());
        assertEquals(0, tight.activeDepth());
    }

    @Test
    void optionalMissingFunctionDoesNotEvaluateArgumentSideEffects() {
        MolangProgram p = MolangProgram.compile("v.touched = 0; v.r = fn.does_not_exist(v.touched = 1) ?? 42; return v.r;");
        MolangContext ctx = new MolangContext(Map.of(), Map.of(), Map.of(), budget(10_000, 128));
        assertEquals(42.0, p.evaluate(ctx), 1e-9);
        assertEquals(0.0, ctx.variables().get("touched"), 1e-9);
    }
}
