package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.budget;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Bedrock-style {@code for_each} over lazy ranges, replacing the previous "always UNSUPPORTED" test.
 * <p>
 * The shapes checked here follow the reference runtime where it has an opinion: three arguments with
 * an lvalue target ({@code StandardBindings.java:53-68}), element bound before each body run and
 * {@code break}/{@code return} leaving the loop ({@code ExpressionEvaluatorImpl.java:294-301}),
 * {@code continue}/{@code break} semantics shared with {@code loop}
 * ({@code ExpressionEvaluatorImpl.java:259-284}). Range literals are {@code beyond} the reference:
 * its lexer has a {@code DOT} token but no range operator, so it can never parse {@code 0..9}.
 * <p>
 * Iteration order is fixed: inclusive endpoints, ascending when the end is not below the start,
 * descending otherwise, and an explicit stride keeps the endpoints' direction. Every iteration
 * charges one {@code ScriptBudget} step, so a huge literal fails with {@code STEPS} instead of
 * running (or allocating) unboundedly.
 */
class MolangForEachTest {
    private static MolangContext context() { return new MolangContext(Map.of(), Map.of(), Map.of(), budget()); }

    private static MolangContext context(ScriptBudget budget) { return new MolangContext(Map.of(), Map.of(), Map.of(), budget); }

    private static double run(String source) { return MolangProgram.compile(source).evaluate(context()); }

    @Test void rangeIteratesAscendingInclusiveOfBothEnds() {
        var context = context();
        assertEquals(10, MolangProgram.compile(
                "v.sum = 0; for_each('v.part', 0..4, { v.sum = v.sum + v.part; }); return v.sum;").evaluate(context), 1e-9);
        // The bound variable is an ordinary persistent v.* slot, visible after the loop.
        assertEquals(4, context.typedVariables().get("part").number(), 0.0);
    }

    @Test void unquotedLeftValueIsAcceptedAsTheTarget() {
        assertEquals(6, run("v.sum = 0; for_each(v.item, 0..3, { v.sum = v.sum + v.item; }); return v.sum;"), 1e-9);
    }

    @Test void dottedTargetWritesTheStructFieldItNames() {
        assertEquals(2, run("for_each('v.slot.x', 0..2, { }); return v.slot.x;"), 1e-9);
        assertEquals(2, run("for_each(v.slot.y, 0..2, { }); return v.slot.y;"), 1e-9);
    }

    @Test void rangeDescendsWhenTheEndIsBelowTheStart() {
        // 4,3,2,1,0 folded into a decimal trace; a wrong order would change the number.
        assertEquals(43_210, run("for_each('v.part', 4..0, { v.trace = v.trace * 10 + v.part; }); return v.trace;"), 1e-9);
    }

    @Test void explicitStrideWalksEverySecondValue() {
        assertEquals(30, run("v.sum = 0; for_each('v.i', 0..10..2, { v.sum = v.sum + v.i; }); return v.sum;"), 1e-9);
        assertEquals(10, run("for_each('v.i', 0..10..2, { }); return v.i;"), 1e-9);
    }

    @Test void aStridePointingAwayFromTheEndIsEmpty() {
        assertEquals(0, run("for_each('v.i', 0..9..-1, { v.n = v.n + 1; }); return v.n;"), 1e-9);
        assertEquals(0, run("for_each('v.i', 0..9..0, { v.n = v.n + 1; }); return v.n;"), 1e-9);
    }

    @Test void endpointsMayBeVariablesAndAreEvaluatedOnce() {
        var context = context();
        assertEquals(4, MolangProgram.compile(
                "v.count = 3; for_each('v.i', 0..v.count, { v.n = v.n + 1; }); return v.n;").evaluate(context), 1e-9);
        // The end is read when the loop starts, so growing the endpoint inside the body cannot
        // extend the iteration.
        var narrowed = context();
        assertEquals(4, MolangProgram.compile(
                "v.count = 3; for_each('v.i', 0..v.count, { v.count = v.count + 1; v.n = v.n + 1; }); return v.n;")
                .evaluate(narrowed), 1e-9);
        assertEquals(7, narrowed.typedVariables().get("count").number(), 0.0);
    }

    @Test void forEachNestsTwoLevels() {
        assertEquals(4, run("for_each('v.i', 0..1, { for_each('v.j', 0..1, { v.n = v.n + 1; }); }); return v.n;"), 1e-9);
    }

    @Test void breakLeavesOnlyTheInnermostLoop() {
        assertEquals(2, run("for_each('v.i', 0..1, { for_each('v.j', 0..9, { v.n = v.n + 1; break; }); }); return v.n;"), 1e-9);
    }

    @Test void breakExitsBeforeTheBodyFinishes() {
        assertEquals(3, run("for_each('v.i', 0..9, { v.i > 2 ? break; v.n = v.n + 1; }); return v.n;"), 1e-9);
    }

    @Test void continueSkipsTheRestOfTheIteration() {
        assertEquals(2, run("for_each('v.i', 0..4, { v.i > 1 ? continue; v.n = v.n + 1; }); return v.n;"), 1e-9);
    }

    @Test void twoArgumentFormIteratesWithoutBinding() {
        assertEquals(3, run("for_each(0..2, { v.n = v.n + 1; }); return v.n;"), 1e-9);
    }

    @Test void twoArgumentFormAcceptsAVariableThatAlreadyHoldsACollection() {
        var context = new MolangContext(new SceneInputs(Map.of()),
                Map.of("list", MolangValue.range(0, 2, 1)), Map.of(), budget());
        assertEquals(3, MolangProgram.compile("for_each(v.list, { v.n = v.n + 1; }); return v.n;").evaluate(context), 1e-9);
    }

    @Test void absentCollectionSourceIteratesZeroTimes() {
        // The reference runs the body only for a real Iterable and skips otherwise
        // (StandardBindings.java:60-63), so an unset source stays a no-op instead of an error.
        assertEquals(7, run("v.n = 7; for_each('v.x', v.list, { v.n = v.n + 1; }); return v.n;"), 1e-9);
    }

    @Test void aScalarSourceIsAVisibleError() {
        var error = assertThrows(MolangException.class,
                () -> MolangProgram.compile("for_each('v.i', 3, { v.n = v.n + 1; });").evaluate(context()));
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
        assertTrue(error.getMessage().contains("for_each"), error.getMessage());
    }

    @Test void randomStateAdvancesDeterministicallyInsideTheLoop() {
        String source = "for_each('v.i', 0..4, { v.r = v.r + math.random(0, 1); }); return v.r;";
        var first = new MolangContext(Map.of(), Map.of(), Map.of(), budget(), 42);
        var second = new MolangContext(Map.of(), Map.of(), Map.of(), budget(), 42);
        assertEquals(MolangProgram.compile(source).evaluate(first), MolangProgram.compile(source).evaluate(second), 0.0);
        assertEquals(first.randomState(), second.randomState());
    }

    @Test void theIterationBudgetStopsAMillionStepRange() {
        var tight = new ScriptBudget(500, 128, new CancellationToken());
        var error = assertThrows(MolangException.class,
                () -> MolangProgram.compile("for_each('v.i', 0..999999, { v.n = v.n + 1; });").evaluate(context(tight)));
        assertEquals(MolangException.Reason.STEPS, error.reason());
        assertEquals(0, tight.remainingSteps());
    }

    @Test void aMillionIterationRangeIsBoundedByTheBudgetInsteadOfMemory() {
        var tight = new ScriptBudget(1_000_000, 128, new CancellationToken());
        var error = assertThrows(MolangException.class,
                () -> MolangProgram.compile("for_each('v.i', 0..999999, { v.n = v.n + 1; });").evaluate(context(tight)));
        assertEquals(MolangException.Reason.STEPS, error.reason());
    }

    @Test void oneBillionIterationLiteralCompilesAsOneSmallValue() {
        // Lazy representation: the count is arithmetic, not an allocated list.
        var range = MolangValue.range(0, 1_000_000_000, 1);
        assertEquals(1_000_000_001L, range.count());
        var program = MolangProgram.compile("for_each('v.i', 0..1000000000, { v.n = v.n + 1; });");
        var error = assertThrows(MolangException.class,
                () -> program.evaluate(context(new ScriptBudget(10_000, 128, new CancellationToken()))));
        assertEquals(MolangException.Reason.STEPS, error.reason());
    }

    @Test void deepNestingIsBoundedByTheParserDepthLimit() {
        StringBuilder source = new StringBuilder("v.n = 0;");
        for (int level = 0; level < 200; level++) source.append("for_each('v.i', 0..1, {");
        source.append("v.n = v.n + 1;");
        for (int level = 0; level < 200; level++) source.append("});");
        source.append(" return v.n;");
        var error = assertThrows(MolangException.class, () -> MolangProgram.compile(source.toString()));
        assertEquals(MolangException.Reason.SYNTAX, error.reason());
    }

    @Test void aThousandIterationsEvaluateDeterministicallyAndWithinABoundedTime() {
        var program = MolangProgram.compile("for_each('v.i', 0..999, { v.n = v.n + 1; }); return v.n;");
        var context = new MolangContext(Map.of(), Map.of(), Map.of(), new ScriptBudget(200_000_000, 128, new CancellationToken()));
        // v.* persists between evaluations, so n advances to 1000, 2000, ... without resetting it.
        for (int run = 1; run <= 40; run++) assertEquals(1000.0 * run, program.evaluate(context));
        long best = Long.MAX_VALUE;
        for (int run = 0; run < 7; run++) {
            var timedContext = new MolangContext(Map.of(), Map.of(), Map.of(), new ScriptBudget(200_000_000, 128, new CancellationToken()));
            long started = System.nanoTime();
            double result = program.evaluate(timedContext);
            best = Math.min(best, System.nanoTime() - started);
            assertEquals(1000.0, result, 0.0, "every timed loop increments exactly one thousand times");
            assertEquals(999.0, timedContext.typedVariables().get("i").number(), 0.0);
        }
        // This is a wall-clock smoke test, not a microbenchmark gate. The shared macOS x86 CI
        // runner observed 1.5ms for a correct loop; leave a wide ceiling against regressions.
        System.out.println("for_each: 1000 iterations best-of-7 = " + best / 1000.0 + " us");
        assertTrue(best < 100_000_000L, "1000 iterations took " + best / 1000.0 + " us");
    }
}
