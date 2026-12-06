package dev.spm.core.scene;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.budget;
import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code this} is a reserved <em>name</em> in the reference runtime but carries no binding, so its
 * authored value there is the constant 0. Evidence: {@code MolangNames.RESERVED_ROOTS} reserves
 * {@code this} (MolangNames.java:11) so it can never be a mod namespace, while {@code PrimaryBinding}
 * registers no entry for it (PrimaryBinding.java:31-44); the reference parser rejects an unresolved
 * root identifier with {@code "Failed to get property: this"} (MolangParserImpl.java:126-129), and the
 * model-content entry point turns that parse failure into the constant 0
 * (docs/architecture/animation/molang-runtime.md:106). It is not a read of {@code q.anim_time}, of the
 * current channel value, or of any other context value — those are pinned below.
 */
class MolangThisKeywordTest {
    private static MolangContext context() {
        return new MolangContext(Map.of(), Map.of(), Map.of(), budget());
    }

    private static double evaluate(String source) {
        return MolangProgram.compile(source).evaluate(context());
    }

    @Test void bareThisAndMinusThisAreTheReferencePlaceholderZero() {
        assertEquals(0, evaluate("this"));
        // The unary minus keeps the signed zero (-0.0), which is still zero when compared numerically.
        assertTrue(evaluate("-this") == 0);
        assertEquals(0, evaluate("this*100"));
        assertEquals(5, evaluate("this+5"));
        assertEquals(1, evaluate("this==0"));
        assertEquals(1, evaluate("!this"));
    }

    @Test void thisIsNotAContextOrChannelRead() {
        var context = new MolangContext(Map.of("anim_time", 1.5, "life_time", 40.0), Map.of(), Map.of(), budget());
        assertEquals(0, MolangProgram.compile("this").evaluate(context));
        // The values `this` would stand for if it were a context read stay reachable only by name.
        assertEquals(1.5, MolangProgram.compile("q.anim_time").evaluate(context), 1e-9);
        assertEquals(40, MolangProgram.compile("q.life_time").evaluate(context), 1e-9);
    }

    @Test void thisStaysAssignableAndComposableLikeAnyConstant() {
        var context = context();
        MolangProgram.compile("v.mirror = this + 3;").evaluate(context);
        assertEquals(3, context.typedVariables().get("mirror").number(), 1e-9);
    }

    /**
     * A property access on the unbound root is not silently zeroed: this subset fails loud at compile
     * instead of reproducing the reference's parse-failure-to-zero degradation, so an authored typo is
     * reported where it happens.
     */
    @Test void propertyAccessOnThisIsRejectedExplicitly() {
        var error = assertThrows(MolangException.class, () -> MolangProgram.compile("this.position"));
        assertEquals(MolangException.Reason.UNSUPPORTED, error.reason());
        assertTrue(error.getMessage().contains("this"), error.getMessage());
    }
}
