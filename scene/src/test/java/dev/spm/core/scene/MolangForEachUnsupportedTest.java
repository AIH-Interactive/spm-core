package dev.spm.core.scene;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.budget;
import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code for_each} stays unimplemented, and that is the aligned choice rather than an omission.
 * <p>
 * The reference runtime does register a {@code for_each} function
 * ({@code StandardBindings.FOR_EACH_FUNC}, StandardBindings.java:53-68), but its shape cannot be
 * carried over by itself: the first argument must be an {@code AssignableVariableExpression} (an
 * lvalue), the second is read with {@code args.getValue(ctx, 1)} and must be a Java {@code Iterable}
 * ({@code ExpressionEvaluatorImpl.visitForEach}), and the third must be an
 * {@code ExecutionScopeExpression} block. Nothing in that Molang dialect can <em>produce</em> an
 * iterable: the lexer has no range token (token kinds carry {@code DOT} only) and no array literal
 * (MolangLexerImpl.java:272 only lexes {@code [} for indexing), and no binding returns a collection.
 * So the Bedrock spelling {@code for_each('v.x', 0..9, {…})} cannot even parse in the reference — it
 * lands on the parse-failure path that yields the constant 0
 * (docs/architecture/animation/molang-runtime.md:106).
 * <p>
 * Inventing range semantics would therefore add iteration the reference never executes, so this
 * subset rejects both spellings at compile time with an explicit reason instead of silently looping
 * or silently zeroing.
 */
class MolangForEachUnsupportedTest {
    @Test void bedrockRangeFormIsAnExplicitUnsupportedStatement() {
        var error = assertThrows(MolangException.class,
                () -> MolangProgram.compile("for_each('v.x', 0..9, { v.sum = v.sum + 1; });"));
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
        assertTrue(error.getMessage().contains("for_each"), error.getMessage());
        assertTrue(error.getMessage().contains("loop"), error.getMessage());
    }

    @Test void iterableFormIsRejectedWithTheSameReason() {
        var error = assertThrows(MolangException.class,
                () -> MolangProgram.compile("for_each('v.x', v.list, { v.sum = v.sum + 1; });"));
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
        assertTrue(error.getMessage().contains("for_each"), error.getMessage());
    }

    @Test void forEachIsRejectedBeforeItsArgumentsAreParsed() {
        // The statement is unsupported in every spelling, including one whose body is empty.
        var error = assertThrows(MolangException.class, () -> MolangProgram.compile("for_each('v.x', 0..1, {});"));
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
    }

    @Test void aBareRangeLiteralIsReportedAsARangeNotAsAMalformedNumber() {
        var error = assertThrows(MolangException.class, () -> MolangProgram.compile("v.x = 0..9;"));
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
        assertTrue(error.getMessage().contains("range"), error.getMessage());
    }

    /** The supported iteration statement stays available and bounded, so callers have a replacement. */
    @Test void loopRemainsTheSupportedBoundedIterationStatement() {
        var context = new MolangContext(Map.of(), Map.of(), Map.of(), budget());
        assertEquals(3, MolangProgram.compile("v.n = 0; loop(3, { v.n = v.n + 1; }); return v.n;").evaluate(context), 1e-9);
        assertEquals(3, context.typedVariables().get("n").number(), 1e-9);
        // `break` inside loop is the escape hatch a for_each early-exit would have provided.
        assertEquals(1, MolangProgram.compile("v.k = 0; loop(10, { v.k = v.k + 1; break; }); return v.k;").evaluate(context), 1e-9);
    }
}
