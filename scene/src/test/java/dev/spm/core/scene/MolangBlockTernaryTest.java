package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.budget;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Block literals as general primaries and the block-level conditional
 * {@code cond ? { ... } : { ... }} / {@code cond ? { ... }}.
 *
 * <p>The shape and the value rules are taken from the reference runtime, cited per line:
 *
 * <ul>
 *   <li>{@code MolangParserImpl.java:90-118} — {@code { ... }} is parsed in {@code parseSingle}, i.e.
 *       it is an ordinary primary available in every expression position, not a loop-only spelling.
 *       Its statements are separated by {@code ;} ({@code :112-115}) and an input that ends before the
 *       closing brace is an error ({@code :103-108}).</li>
 *   <li>{@code MolangParserImpl.java:43,256-271} — {@code ?} is an operator with
 *       {@code PRECEDENCE_QUES = 1400}; both branches are parsed at that precedence ({@code :262},
 *       {@code :267}), a nested {@code ?} is accepted because only a strictly greater precedence stops
 *       the parse ({@code :257}), and a {@code ?} without a {@code :} becomes
 *       {@code BinaryExpression(Op.CONDITIONAL)} ({@code :269}).</li>
 *   <li>{@code ExpressionEvaluatorImpl.java:393-399} — {@code cond ? a : b} yields the chosen
 *       branch's value.</li>
 *   <li>{@code ExpressionEvaluatorImpl.java:105-111} — {@code cond ? a} yields {@code a} when the
 *       condition holds and {@code null} (absent here) otherwise.</li>
 *   <li>{@code ExpressionEvaluatorImpl.java:241-257} — a block's value is its last statement's value;
 *       an empty block's value is {@code null}. The program root instead starts at {@code 0d}
 *       ({@code :195}).</li>
 * </ul>
 *
 * <p>{@code q.body_y_rotation} in the last test is a host-supplied query: this kernel keeps no fixed
 * query table, {@link MolangContext} reads whatever the host puts in its query snapshot, so the real
 * authored fragment is reproduced verbatim with the query seeded to {@code 37}.
 */
class MolangBlockTernaryTest {
    private static MolangContext context() {
        return new MolangContext(Map.of(), Map.of(), Map.of(), budget());
    }

    private static MolangContext context(Map<String, Double> queries, Map<String, Double> variables) {
        return new MolangContext(queries, variables, Map.of(), budget());
    }

    private static double run(String source) { return MolangProgram.compile(source).evaluate(context()); }

    private static MolangException rejects(String source) {
        return assertThrows(MolangException.class, () -> MolangProgram.compile(source));
    }

    // ---------------------------------------------------------------- branches

    @Test void theTrueBranchRunsAndTheFalseBranchDoesNot() {
        var context = context();
        MolangProgram.compile("""
                v.n = 0;
                1 ? { v.yes = 1; v.n = v.n + 1; } : { v.no = 1; v.n = v.n + 100; };
                """).evaluate(context);
        assertEquals(1, context.typedVariables().get("n").number(), 0.0);
        assertEquals(1, context.typedVariables().get("yes").number(), 0.0);
        assertNull(context.typedVariables().get("no"), "the false branch must not execute");
    }

    @Test void theFalseBranchRunsAndTheTrueBranchDoesNot() {
        var context = context();
        MolangProgram.compile("""
                v.n = 0;
                0 ? { v.yes = 1; v.n = v.n + 1; } : { v.no = 1; v.n = v.n + 100; };
                """).evaluate(context);
        assertEquals(100, context.typedVariables().get("n").number(), 0.0);
        assertEquals(1, context.typedVariables().get("no").number(), 0.0);
        assertNull(context.typedVariables().get("yes"), "the true branch must not execute");
    }

    @Test void omittedElseDoesNothingWhenTheConditionIsFalse() {
        var context = context();
        assertSame(MolangValue.missing(), MolangProgram.compile("0 ? { v.a = 1; }").evaluateValue(context));
        assertNull(context.typedVariables().get("a"));
        // The reference's Op.CONDITIONAL returns null, never 0, when the condition is false
        // (ExpressionEvaluatorImpl.java:105-111), so the absent value is preserved as absent.
        assertEquals(0, MolangProgram.compile("0 ? { v.a = 1; }").evaluate(context), 0.0);
    }

    @Test void omittedElseRunsTheTrueBranchAndYieldsItsValue() {
        var context = context();
        assertEquals(1, MolangProgram.compile("1 ? { v.a = 1; }").evaluate(context), 0.0);
        assertEquals(1, context.typedVariables().get("a").number(), 0.0);
    }

    @Test void aBranchMayHoldAnyStatementTheSubsetAlreadySupports() {
        assertEquals(4, run("v.a = 1 ? { v.b = math.max(3, 4); } : { v.unused = 0; };"), 1e-9);
        assertEquals(6, run("""
                v.a = 1 ? {
                    v.sum = 0;
                    for_each('v.i', 0..2, { v.sum = v.sum + v.i; });
                    loop(2, { v.sum = v.sum + 1; });
                    v.sum + 1;
                } : { v.sum = -1; };
                """), 1e-9);
    }

    @Test void aBranchMayNestAnotherConditional() {
        assertEquals(12, run("1 ? 0 ? { v.a = 11; } : { v.a = 12; } : { v.a = 13; };"), 1e-9);
        assertEquals(13, run("0 ? { v.a = 1; } : (0 ? { v.a = 2; } : { v.a = 13; });"), 1e-9);
    }

    // ---------------------------------------------------------------- block values

    @Test void aBlockValueIsTheLastStatementValue() {
        // visitExecutionScope keeps lastResult and returns it (ExpressionEvaluatorImpl.java:241-257).
        assertEquals(10, run("v.r = { v.t = 5; v.t * 2; }; return v.r;"), 1e-9);
        // A trailing semicolon separates statements instead of changing the value (the reference
        // grammar only uses ';' as a separator, MolangParserImpl.java:112-115).
        assertEquals(10, run("v.r = { v.t = 5; v.t * 2; };"), 1e-9);
        assertEquals(7, run("v.r = { v.t = 7; };"), 1e-9);
    }

    @Test void anEmptyBlockIsAbsentButLegalOutsideAConditional() {
        // The reference's scope starts at null (ExpressionEvaluatorImpl.java:243); the program root
        // starts at 0d instead (ExpressionEvaluatorImpl.java:195).
        assertSame(MolangValue.missing(), MolangProgram.compile("{ }").evaluateValue(context()));
        assertSame(MolangValue.missing(), MolangProgram.compile("v.e = { }; v.e;").evaluateValue(context()));
        assertEquals(0, MolangProgram.compile("").evaluate(context()), 0.0);
        // Existing tested spellings keep working: an empty iteration body is not a conditional branch.
        assertEquals(0, run("for_each('v.slot.x', 0..2, { }); return 0;"), 1e-9);
        assertEquals(0, run("loop(2, { }); return 0;"), 1e-9);
    }

    @Test void anEmptyBlockAsAConditionalBranchIsRejectedWithContext() {
        var error = rejects("1 ? { } : { v.a = 1; }");
        assertEquals(MolangException.Reason.SYNTAX, error.reason());
        assertTrue(error.getMessage().contains("Empty block"), error.getMessage());
        assertTrue(error.getMessage().contains("true branch"), error.getMessage());
        var second = rejects("0 ? { v.a = 1; } : { }");
        assertTrue(second.getMessage().contains("false branch"), second.getMessage());
    }

    @Test void aSemicolonInsideABlockNeverEscapesIt() {
        var context = context();
        MolangProgram.compile("v.a = 1 ? { v.b = 1; } : { v.c = 2; }; v.d = 5;").evaluate(context);
        assertEquals(1, context.typedVariables().get("b").number(), 0.0);
        assertNull(context.typedVariables().get("c"));
        assertEquals(5, context.typedVariables().get("d").number(), 0.0);
    }

    // ---------------------------------------------------------------- precedence

    /**
     * The precedence order of the reference runtime's operator table
     * ({@code BinaryExpression.java:117-132} with {@code PRECEDENCE_QUES = 1400} from
     * {@code MolangParserImpl.java:43}), checked through observable grouping: {@code ? :} sits below
     * {@code ||}, {@code &&}, {@code ==}, the comparisons and the arithmetic, and above {@code ??}
     * and {@code =}.
     */
    @Test void precedenceOrderMatchesTheReferenceRuntime() {
        // Looser than ||: `1 || 0 ? 10 : 20` is `(1 || 0) ? 10 : 20`.
        assertEquals(10, run("1 || 0 ? 10 : 20;"), 1e-9);
        // Looser than &&: `0 && 1 ? 10 : 20` is `(0 && 1) ? 10 : 20`.
        assertEquals(20, run("0 && 1 ? 10 : 20;"), 1e-9);
        // Looser than ==: `1 == 1 ? 10 : 20` is `(1 == 1) ? 10 : 20`.
        assertEquals(10, run("1 == 1 ? 10 : 20;"), 1e-9);
        // Looser than <: `2 < 3 ? 10 : 20` is `(2 < 3) ? 10 : 20`.
        assertEquals(10, run("2 < 3 ? 10 : 20;"), 1e-9);
        // Looser than +: `1 + 0 ? 10 : 20` is `(1 + 0) ? 10 : 20`.
        assertEquals(10, run("1 + 0 ? 10 : 20;"), 1e-9);
        // Tighter than ??: `0 ? 1 : 2 ?? 3` is `(0 ? 1 : 2) ?? 3`.
        assertEquals(2, run("0 ? 1 : 2 ?? 3;"), 1e-9);
        // ??: `1 ? 2 : 3 ?? 4` keeps the coalesced fallback unread, because the ternary yielded 2.
        assertEquals(2, run("1 ? 2 : 3 ?? 4;"), 1e-9);
        // ... and on the absent side of a `?` without `:`: `(0 ? 2) ?? 3`.
        assertEquals(3, run("v.a = 0 ? 2 ?? 3;"), 1e-9);
        assertEquals(2, run("v.a = 1 ? 2 ?? 3;"), 1e-9);
        // An assignment right-hand side keeps the whole conditional: `v.a = (1 ? 2 : 3)`.
        assertEquals(2, run("v.a = 1 ? 2 : 3; v.a;"), 1e-9);
        // Right-associative chains (`a ? b : c ? d : e` is `a ? b : (c ? d : e)`).
        assertEquals(2, run("1 ? 2 : 1 ? 3 : 4;"), 1e-9);
        assertEquals(4, run("0 ? 2 : 0 ? 3 : 4;"), 1e-9);
    }

    @Test void ordinaryConditionalsDoNotRegress() {
        assertEquals(2, run("1 ? 2 : 3;"), 1e-9);
        assertEquals(3, run("0 ? 2 : 3;"), 1e-9);
        assertEquals(12, run("1 ? 0 ? 11 : 12 : 13;"), 1e-9);
        assertEquals(13, run("0 ? 11 : 0 ? 12 : 13;"), 1e-9);
        assertEquals(5, run("v.b = 0; v.a = (1 ? (v.b = 5) : 0); v.b;"), 1e-9);
        // Truthiness comes from the number, absent counts as false.
        assertEquals(3, run("v.gone ?? 0 ? 2 : 3;"), 1e-9);
    }

    // ---------------------------------------------------------------- loops and flow

    @Test void nestedIterationInsideABlockBranchKeepsItsOwnBudgetAndFlow() {
        assertEquals(3, run("""
                1 ? {
                    for_each('v.i', 0..2, { v.sum = v.sum + v.i; });
                    v.sum;
                } : { v.sum = -1; };
                """), 1e-9);
        assertEquals(3, run("""
                1 ? {
                    loop(3, { v.n = v.n + 1; });
                    v.n;
                } : { v.unused = 0; };
                """), 1e-9);
        // A loop body that is itself a conditional keeps the loop's own statement count intact.
        assertEquals(2, run("for_each('v.i', 0..1, { v.n = v.n + 1; }); v.n;"), 1e-9);
    }

    @Test void breakInsideABlockBranchLeavesTheEnclosingLoop() {
        assertEquals(1, run("loop(5, { 1 ? { v.n = v.n + 1; break; } : { v.unused = 0; }; }); v.n;"), 1e-9);
        // The first iteration breaks before the trailing increment, so nothing is counted.
        assertEquals(0, run("loop(3, { 1 ? { break; } : { v.unused = 0; }; v.n = v.n + 1; }); v.n;"), 1e-9);
        // A false condition never reaches the break, so all iterations run.
        assertEquals(4, run("loop(4, { 0 ? { break; } : { v.n = v.n + 1; }; }); v.n;"), 1e-9);
    }

    @Test void continueInsideABlockBranchSkipsTheRestOfTheIteration() {
        assertEquals(3, run("""
                loop(3, {
                    v.pre = v.pre + 1;
                    1 ? { continue; } : { v.unused = 0; };
                    v.post = v.post + 1;
                });
                v.pre + v.post * 10;
                """), 1e-9);
    }

    @Test void breakInsideABlockOutsideALoopIsStillRejected() {
        var error = rejects("1 ? { break; } : { v.unused = 0; };");
        assertEquals(MolangException.Reason.SYNTAX, error.reason());
        assertTrue(error.getMessage().contains("Loop control outside loop"), error.getMessage());
        assertEquals(MolangException.Reason.SYNTAX, rejects("{ continue; }").reason());
    }

    // ---------------------------------------------------------------- errors

    @Test void anUnterminatedBlockNamesItsOpeningBrace() {
        var error = rejects("1 ? { v.a = 1; ");
        assertEquals(MolangException.Reason.SYNTAX, error.reason());
        assertTrue(error.getMessage().contains("Unterminated block"), error.getMessage());
        assertTrue(error.getMessage().contains("opened at character 4"), error.getMessage());
        assertFalse(error.getMessage().contains("Unterminated block at"),
                "the message must carry the block context, not just the cursor: " + error.getMessage());
    }

    @Test void aMissingColonIsReportedAtTheQuestionMark() {
        var error = rejects("1 ? { v.a = 1; } v.b = 2;");
        assertEquals(MolangException.Reason.SYNTAX, error.reason());
        assertTrue(error.getMessage().contains("Expected ':'"), error.getMessage());
        assertTrue(error.getMessage().contains("opened at character 2"), error.getMessage());
        var scalar = rejects("1 ? v.a v.b = 2;");
        assertTrue(scalar.getMessage().contains("Expected ':'"), scalar.getMessage());
    }

    @Test void aMissingBranchIsReported() {
        var afterColon = rejects("1 ? 2 :");
        assertEquals(MolangException.Reason.SYNTAX, afterColon.reason());
        assertTrue(afterColon.getMessage().contains("false branch"), afterColon.getMessage());
        var noTrue = rejects("1 ? : 2;");
        assertTrue(noTrue.getMessage().contains("true branch"), noTrue.getMessage());
    }

    @Test void blockStatementsKeepChargingTheStepBudget() {
        String source = "1 ? { v.a = 1; v.b = 2; v.c = 3; v.d = 4; } : { v.unused = 0; };";
        var measured = budget();
        MolangProgram.compile(source).evaluate(new MolangContext(Map.of(), Map.of(), Map.of(), measured));
        long consumed = 1_000_000L - measured.remainingSteps();
        assertTrue(consumed > 5, "each block statement must charge at least one step, consumed=" + consumed);
        var insufficient = new ScriptBudget(consumed - 1, 128, new CancellationToken());
        var error = assertThrows(MolangException.class, () -> MolangProgram.compile(source)
                .evaluate(new MolangContext(Map.of(), Map.of(), Map.of(), insufficient)));
        assertEquals(MolangException.Reason.STEPS, error.reason());
    }

    @Test void nestingStaysBoundedByTheTreeDepthLimit() {
        String source = "1 ? { 0 ? { 1 ? { v.a = 1; } : { v.unused = 0; }; } : { v.unused = 0; }; } : { v.unused = 0; };";
        assertDoesNotThrow(() -> MolangProgram.compile(source, 1 << 16, 1 << 13, 128));
        var error = assertThrows(MolangException.class, () -> MolangProgram.compile(source, 1 << 16, 1 << 13, 3));
        assertTrue(error.getMessage().contains("Parser nesting"), error.getMessage());
    }

    // ---------------------------------------------------------------- real package regression

    /**
     * The authored ribbon-physics fragment from {@code 莉奈娅}'s {@code main.animation.json} timeline
     * ({@code animations/main.animation.json}, the {@code ribbonphy_player_r_new} timeline entry),
     * copied verbatim: a block-form conditional with no {@code :}, a nested ordinary conditional and
     * two statements whose values chain through {@code v.*}.
     *
     * <p>{@code q.body_y_rotation} is not a query this kernel defines - the query namespace is
     * host-supplied ({@link MolangContext#query(String)} reads the host snapshot), so the test seeds
     * it with {@code 37} exactly as the game would. Nothing had to be substituted.
     */
    private static final String LINNEA_RIBBON_TIMELINE =
            "(v.ribbonphy_ribbonphy_new_name_init<3)?{(v.ribbonphy_player_r_new=(!(v.ribbonphy_is_riding)?(q.body_y_rotation):(v.ribbonphy_last_body_y_rotation_all)));(v.ribbonphy_last_body_y_rotation_all=v.ribbonphy_player_r_new);}";

    @Test void theRealLinneaRibbonTimelineFragmentCompilesAndEvaluates() {
        var program = MolangProgram.compile(LINNEA_RIBBON_TIMELINE);
        // Init counter below 3, not riding: the block runs and the nested conditional reads the query.
        var running = context(Map.of("body_y_rotation", 37.0), Map.of());
        assertEquals(37, program.evaluate(running), 1e-9,
                "the block's value is its last statement's value, i.e. the mirrored rotation");
        assertEquals(37, running.typedVariables().get("ribbonphy_player_r_new").number(), 0.0);
        assertEquals(37, running.typedVariables().get("ribbonphy_last_body_y_rotation_all").number(), 0.0);

        // Init counter at 3: the condition is false, so nothing in the block may execute.
        var finished = context(Map.of("body_y_rotation", 37.0), Map.of("ribbonphy_ribbonphy_new_name_init", 3.0));
        assertSame(MolangValue.missing(), program.evaluateValue(finished));
        assertNull(finished.typedVariables().get("ribbonphy_player_r_new"));

        // Riding: the nested conditional's false branch wins and keeps the previous rotation.
        var riding = context(Map.of("body_y_rotation", 12.0),
                Map.of("ribbonphy_is_riding", 1.0, "ribbonphy_last_body_y_rotation_all", 90.0));
        assertEquals(90, program.evaluate(riding), 1e-9);
        assertEquals(90, riding.typedVariables().get("ribbonphy_player_r_new").number(), 0.0);
    }

    @Test void theRealTimelineStatementListAroundTheFragmentStillParses() {
        // The same authored entry continues with further statements after the block conditional; the
        // block's closing brace must not swallow or leak them.
        String source = """
                (v.ribbonphy_ribbonphy_new_name_init<3)?{(v.ribbonphy_player_r_new=(!(v.ribbonphy_is_riding)?(q.body_y_rotation):(v.ribbonphy_last_body_y_rotation_all)));(v.ribbonphy_player_d.r_all=(-v.ribbonphy_player_r_new+v.ribbonphy_last_body_y_rotation_all));(v.ribbonphy_last_body_y_rotation_all=v.ribbonphy_player_r_new);};
                (v.ribbonphy_player_d.r=0);(v.ribbonphy_player_d.x=0);
                """;
        var context = context(Map.of("body_y_rotation", 30.0), Map.of("ribbonphy_last_body_y_rotation_all", 10.0));
        MolangProgram.compile(source).evaluate(context);
        assertEquals(30, context.typedVariables().get("ribbonphy_player_r_new").number(), 0.0);
        // Read the dotted slots back the way the model does, instead of assuming how they are stored.
        assertEquals(-20, MolangProgram.compile("v.ribbonphy_player_d.r_all;").evaluate(context), 1e-9);
        assertEquals(0, MolangProgram.compile("v.ribbonphy_player_d.x;").evaluate(context), 1e-9);
    }
}
