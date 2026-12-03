package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionCatalog;
import dev.spm.core.api.action.ActionId;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Composition and boundary behaviour of the {@link ActionTrigger} predicate tree. */
class ActionTriggerTest {

    private static ActionContext context() {
        return ActionContext.builder().build();
    }

    @Test
    void alwaysAndNeverAreConstantTriggers() {
        assertTrue(ActionTrigger.always().matches(context()));
        assertFalse(ActionTrigger.never().matches(context()));
    }

    @Test
    void compositeTriggersShortCircuitAndCompose() {
        ActionContext ctx = context();
        ActionTrigger yes = ActionTrigger.of(c -> true);
        ActionTrigger no = ActionTrigger.of(c -> false);

        assertTrue(ActionTrigger.allOf(yes, yes).matches(ctx));
        assertFalse(ActionTrigger.allOf(yes, no).matches(ctx));
        assertTrue(ActionTrigger.allOf(List.of(yes)).matches(ctx));
        assertTrue(ActionTrigger.anyOf(no, yes).matches(ctx));
        assertFalse(ActionTrigger.anyOf(no, no).matches(ctx));
        assertFalse(ActionTrigger.anyOf(List.of()).matches(ctx));
        assertTrue(ActionTrigger.not(no).matches(ctx));
        assertFalse(ActionTrigger.not(yes).matches(ctx));
    }

    @Test
    void childListsAreFrozenAndNullChildrenAreRejected() {
        ActionTrigger.AllOf all = (ActionTrigger.AllOf) ActionTrigger.allOf(ActionTrigger.always());
        assertThrows(UnsupportedOperationException.class, () -> all.triggers().add(ActionTrigger.never()));
        assertThrows(NullPointerException.class, () -> ActionTrigger.not(null));
        assertThrows(NullPointerException.class, () -> ActionTrigger.allOf((ActionTrigger[]) null));
        assertThrows(NullPointerException.class, () -> ActionTrigger.of(null));
    }

    @Test
    void molangPredicateRejectsBlankExpressionsAndNeverFiresWithoutAnEvaluator() {
        assertThrows(IllegalArgumentException.class, () -> ActionTrigger.molang(" "));
        assertThrows(IllegalArgumentException.class, () -> ActionTrigger.molang(null));
        assertFalse(ActionTrigger.molang("v.anim_jump").matches(context()));

        ActionContext evaluated = ActionContext.builder()
                .molangEvaluator("v.anim_jump"::equals)
                .build();
        assertTrue(ActionTrigger.molang("v.anim_jump").matches(evaluated));
    }

    @Test
    void scriptPredicateOnlyAcceptsRegisteredCatalogActions() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        ActionId idle = ActionId.of("action.idle");

        assertThrows(IllegalArgumentException.class, () -> ActionTrigger.script(" ", idle, catalog));
        assertThrows(IllegalArgumentException.class,
                () -> ActionTrigger.script("wave", ActionId.of("action.not_registered"), catalog));
        assertThrows(NullPointerException.class, () -> ActionTrigger.script("wave", null, catalog));

        ActionTrigger.ScriptPredicate predicate = (ActionTrigger.ScriptPredicate) ActionTrigger.script("wave", idle, catalog);
        assertFalse(predicate.matches(context()));

        ActionContext fired = ActionContext.builder().scriptEvaluator("wave"::equals).build();
        assertTrue(predicate.matches(fired));
    }

    @Test
    void scriptFactoryWithoutAnExplicitCatalogUsesTheDefaultCatalog() {
        ActionTrigger.ScriptPredicate predicate =
                (ActionTrigger.ScriptPredicate) ActionTrigger.script("wave", ActionId.of("action.wave"));
        assertTrue(ActionCatalog.defaultCatalog().contains(predicate.targetActionId()));
        assertThrows(IllegalArgumentException.class,
                () -> ActionTrigger.script("wave", ActionId.of("action.not_registered")));
    }

    @Test
    void recordsCompareByValue() {
        ActionTrigger a = ActionTrigger.allOf(ActionTrigger.molang("v.a"), ActionTrigger.not(ActionTrigger.never()));
        ActionTrigger b = ActionTrigger.allOf(ActionTrigger.molang("v.a"), ActionTrigger.not(ActionTrigger.never()));
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertSame(ActionTrigger.always(), ActionTrigger.always());
    }
}
