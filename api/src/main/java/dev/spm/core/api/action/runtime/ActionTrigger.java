package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionCatalog;
import dev.spm.core.api.action.ActionId;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Composable predicate tree for triggering semantic actions.
 *
 * <p>Hard contract: scripts and Lua ({@link ScriptPredicate}) may ONLY trigger an existing
 * {@link ActionId} registered in {@link ActionCatalog}. They are never permitted to invent new
 * action IDs or request arbitrary clip names directly.
 */
public sealed interface ActionTrigger permits
        ActionTrigger.AllOf,
        ActionTrigger.AnyOf,
        ActionTrigger.Not,
        ActionTrigger.MolangPredicate,
        ActionTrigger.ScriptPredicate,
        ActionTrigger.ContextPredicate {

    /**
     * Evaluates the trigger against one frame's context.
     *
     * @param context the frame context
     * @return {@code true} when the trigger fires
     */
    boolean matches(ActionContext context);

    /**
     * Returns a trigger that always fires.
     *
     * @return the constant always-firing trigger
     */
    static ActionTrigger always() {
        return ContextPredicate.ALWAYS;
    }

    /**
     * Returns a trigger that never fires.
     *
     * @return the constant never-firing trigger
     */
    static ActionTrigger never() {
        return ContextPredicate.NEVER;
    }

    /**
     * Conjunction of the given triggers.
     *
     * @param triggers the children
     * @return the conjunction
     */
    static ActionTrigger allOf(ActionTrigger... triggers) {
        Objects.requireNonNull(triggers, "triggers");
        return new AllOf(List.of(triggers));
    }

    /**
     * Conjunction of the given triggers.
     *
     * @param triggers the children
     * @return the conjunction
     */
    static ActionTrigger allOf(List<ActionTrigger> triggers) {
        return new AllOf(triggers);
    }

    /**
     * Disjunction of the given triggers.
     *
     * @param triggers the children
     * @return the disjunction
     */
    static ActionTrigger anyOf(ActionTrigger... triggers) {
        Objects.requireNonNull(triggers, "triggers");
        return new AnyOf(List.of(triggers));
    }

    /**
     * Disjunction of the given triggers.
     *
     * @param triggers the children
     * @return the disjunction
     */
    static ActionTrigger anyOf(List<ActionTrigger> triggers) {
        return new AnyOf(triggers);
    }

    /**
     * Negation of a trigger.
     *
     * @param trigger the child
     * @return the negation
     */
    static ActionTrigger not(ActionTrigger trigger) {
        return new Not(trigger);
    }

    /**
     * Molang-expression trigger, evaluated through the context's Host evaluator.
     *
     * @param expression the Molang expression
     * @return the trigger
     */
    static ActionTrigger molang(String expression) {
        return new MolangPredicate(expression);
    }

    /**
     * Script trigger bound to the default catalog.
     *
     * @param signalName the script signal name
     * @param targetActionId the action the signal triggers
     * @return the trigger
     */
    static ActionTrigger script(String signalName, ActionId targetActionId) {
        return new ScriptPredicate(signalName, targetActionId, ActionCatalog.defaultCatalog());
    }

    /**
     * Script trigger bound to an explicit catalog.
     *
     * @param signalName the script signal name
     * @param targetActionId the action the signal triggers
     * @param catalog the catalog that must contain {@code targetActionId}
     * @return the trigger
     */
    static ActionTrigger script(String signalName, ActionId targetActionId, ActionCatalog catalog) {
        return new ScriptPredicate(signalName, targetActionId, catalog);
    }

    /**
     * Wraps an arbitrary context predicate as a trigger.
     *
     * @param predicate the predicate
     * @return the trigger
     */
    static ActionTrigger of(Predicate<ActionContext> predicate) {
        return new ContextPredicate(predicate);
    }

    /**
     * Conjunction; all children must fire, in order, short-circuiting on the first miss.
     *
     * @param triggers the children
     */
    record AllOf(List<ActionTrigger> triggers) implements ActionTrigger {
        public AllOf {
            Objects.requireNonNull(triggers, "triggers");
            triggers = List.copyOf(triggers);
        }

        @Override
        public boolean matches(ActionContext context) {
            Objects.requireNonNull(context, "context");
            for (ActionTrigger trigger : this.triggers) {
                if (!trigger.matches(context)) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Disjunction; any child firing is enough, short-circuiting on the first hit.
     *
     * @param triggers the children
     */
    record AnyOf(List<ActionTrigger> triggers) implements ActionTrigger {
        public AnyOf {
            Objects.requireNonNull(triggers, "triggers");
            triggers = List.copyOf(triggers);
        }

        @Override
        public boolean matches(ActionContext context) {
            Objects.requireNonNull(context, "context");
            for (ActionTrigger trigger : this.triggers) {
                if (trigger.matches(context)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Negation.
     *
     * @param child the negated trigger
     */
    record Not(ActionTrigger child) implements ActionTrigger {
        public Not {
            Objects.requireNonNull(child, "child");
        }

        @Override
        public boolean matches(ActionContext context) {
            Objects.requireNonNull(context, "context");
            return !this.child.matches(context);
        }
    }

    /**
     * Molang expression trigger.
     *
     * @param expression the non-blank Molang expression
     */
    record MolangPredicate(String expression) implements ActionTrigger {
        public MolangPredicate {
            if (expression == null || expression.isBlank()) {
                throw new IllegalArgumentException("Molang expression must be non-blank");
            }
        }

        @Override
        public boolean matches(ActionContext context) {
            Objects.requireNonNull(context, "context");
            return context.evaluateMolang(this.expression);
        }
    }

    /**
     * Script / Lua trigger predicate.
     *
     * <p>Enforces the action-engine boundary at construction time: {@code targetActionId} MUST exist
     * in {@link ActionCatalog}. Arbitrary clip names or unregistered IDs are rejected.
     *
     * @param signalName the non-blank script signal name
     * @param targetActionId the catalog action the signal triggers
     */
    record ScriptPredicate(String signalName, ActionId targetActionId) implements ActionTrigger {
        public ScriptPredicate {
            if (signalName == null || signalName.isBlank()) {
                throw new IllegalArgumentException("Script signal name must be non-blank");
            }
            Objects.requireNonNull(targetActionId, "targetActionId");
            if (!ActionCatalog.defaultCatalog().contains(targetActionId)) {
                throw new IllegalArgumentException(
                        "ScriptPredicate may only trigger registered catalog ActionId, rejected: " + targetActionId);
            }
        }

        /**
         * Creates a script trigger validated against an explicit catalog.
         *
         * @param signalName the script signal name
         * @param targetActionId the action the signal triggers
         * @param catalog the catalog that must contain {@code targetActionId}
         */
        public ScriptPredicate(String signalName, ActionId targetActionId, ActionCatalog catalog) {
            this(validateSignal(signalName), validateCatalogId(targetActionId, catalog));
        }

        private static String validateSignal(String signalName) {
            if (signalName == null || signalName.isBlank()) {
                throw new IllegalArgumentException("Script signal name must be non-blank");
            }
            return signalName;
        }

        private static ActionId validateCatalogId(ActionId id, ActionCatalog catalog) {
            Objects.requireNonNull(id, "targetActionId");
            Objects.requireNonNull(catalog, "catalog");
            if (!catalog.contains(id)) {
                throw new IllegalArgumentException(
                        "ScriptPredicate may only trigger registered catalog ActionId, rejected: " + id);
            }
            return id;
        }

        @Override
        public boolean matches(ActionContext context) {
            Objects.requireNonNull(context, "context");
            return context.evaluateScriptSignal(this.signalName);
        }
    }

    /**
     * Arbitrary context predicate.
     *
     * @param predicate the predicate
     */
    record ContextPredicate(Predicate<ActionContext> predicate) implements ActionTrigger {
        static final ContextPredicate ALWAYS = new ContextPredicate(ctx -> true);
        static final ContextPredicate NEVER = new ContextPredicate(ctx -> false);

        public ContextPredicate {
            Objects.requireNonNull(predicate, "predicate");
        }

        @Override
        public boolean matches(ActionContext context) {
            Objects.requireNonNull(context, "context");
            return this.predicate.test(context);
        }
    }
}
