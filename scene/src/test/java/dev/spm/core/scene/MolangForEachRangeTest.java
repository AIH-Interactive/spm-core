package dev.spm.core.scene;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.budget;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Range literals ({@code a..b}) are a collection value reserved for the {@code for_each} source.
 * <p>
 * Every other position must fail loudly at compile time: a range is never silently {@code 0}, never
 * silently {@code 1} (the old text/structure coercion) and never storable into a variable. This is
 * the replacement for the previous class that asserted {@code for_each} itself was unsupported.
 */
class MolangForEachRangeTest {
    private static MolangException rejects(String source) {
        return assertThrows(MolangException.class, () -> MolangProgram.compile(source));
    }

    @Test void aRangeInAnAssignmentIsRejectedNotStored() {
        var error = rejects("v.x = 0..9;");
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
        assertTrue(error.getMessage().contains("range"), error.getMessage());
        assertTrue(error.getMessage().contains("for_each"), error.getMessage());
    }

    @Test void aRangeAsAReturnValueIsRejected() {
        assertEquals(MolangException.Reason.UNSUPPORTED, rejects("return 0..9;").reason());
    }

    @Test void aRangeAsAFunctionArgumentIsRejected() {
        assertEquals(MolangException.Reason.UNSUPPORTED, rejects("math.max(0..2, 1);").reason());
    }

    @Test void aRangeInAConditionIsRejected() {
        assertEquals(MolangException.Reason.UNSUPPORTED, rejects("(0..2) ? 1 : 2;").reason());
    }

    @Test void aRangeInsideALoopBodyIsRejected() {
        assertEquals(MolangException.Reason.UNSUPPORTED, rejects("loop(2, { v.x = 0..1; });").reason());
    }

    @Test void aRangeInAForEachBodyIsRejected() {
        assertEquals(MolangException.Reason.UNSUPPORTED, rejects("for_each('v.i', 0..2, { v.x = 0..1; });").reason());
    }

    @Test void aRangeInTheTwoArgumentBodyIsRejected() {
        assertEquals(MolangException.Reason.UNSUPPORTED, rejects("for_each(0..2, { v.x = 0..1; });").reason());
    }

    @Test void theLexerKeepsDoubleDotOutOfNumbers() {
        // `1.5..2` is (1.5 .. 2), not one malformed number: endpoints are floored to 1..2.
        assertEquals(3, MolangProgram.compile("for_each('v.i', 1.5..2, { v.n = v.n + v.i; }); return v.n;")
                .evaluate(new MolangContext(Map.of(), Map.of(), Map.of(), budget())), 1e-9);
    }

    @Test void aBareRangeIsReportedAsARangeNotAMalformedNumber() {
        var error = rejects("1..2;");
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
        assertTrue(error.getMessage().contains("range"), error.getMessage());
    }

    @Test void aRangeValueNeverCoercesToANumberOrTruth() {
        var range = MolangValue.range(0, 2, 1);
        assertEquals(3, range.count());
        assertEquals(MolangException.Reason.UNSUPPORTED,
                assertThrows(MolangException.class, range::number).reason());
        assertEquals(MolangException.Reason.UNSUPPORTED,
                assertThrows(MolangException.class, range::truth).reason());
    }

    @Test void theTargetMustBeAnAssignableLeftValue() {
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each(q.x, 0..2, { v.n = 1; });").reason());
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each('q.x', 0..2, { });").reason());
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each('x', 0..2, { });").reason());
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each('nope.x', 0..2, { });").reason());
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each(0..2, v.y, { });").reason());
        // A non-variable left value: `math.pi` is a constant node, not a writable slot.
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each(math.pi, 0..2, { });").reason());
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each('v.', 0..2, { });").reason());
    }

    @Test void tempAndContextTargetsAreAccepted() {
        var context = new MolangContext(Map.of(), Map.of(), Map.of(), budget());
        assertEquals(3, MolangProgram.compile("for_each('t.i', 0..2, { t.n = t.n + 1; }); return t.n;").evaluate(context), 1e-9);
        // `c.*` without a controller scope is the same harmless no-op a plain `c.x = ...` is.
        assertEquals(3, MolangProgram.compile("for_each('c.i', 0..2, { v.n = v.n + 1; }); return v.n;").evaluate(context), 1e-9);
    }

    @Test void malformedCallsStaySyntaxErrors() {
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each('v.i', 0..2, { }, 4);").reason());
        assertEquals(MolangException.Reason.SYNTAX, rejects("for_each('v.i', 0..2);").reason());
    }

    @Test void loopRemainsTheSupportedBoundedIterationStatement() {
        var context = new MolangContext(Map.of(), Map.of(), Map.of(), budget());
        assertEquals(3, MolangProgram.compile("v.n = 0; loop(3, { v.n = v.n + 1; }); return v.n;").evaluate(context), 1e-9);
        assertEquals(1, MolangProgram.compile("v.k = 0; loop(10, { v.k = v.k + 1; break; }); return v.k;").evaluate(context), 1e-9);
    }
}
