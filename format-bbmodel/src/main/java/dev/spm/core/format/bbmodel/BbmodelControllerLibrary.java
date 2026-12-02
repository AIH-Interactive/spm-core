package dev.spm.core.format.bbmodel;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonNumber;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import dev.spm.core.scene.MolangContext;
import dev.spm.core.scene.MolangProgram;
import dev.spm.core.scene.ScriptBudget;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Evaluates the Blockbench animation controllers a {@link ModelDocument} archives.
 *
 * <p>A Host that had to drive {@code animation_controllers} itself ended up discarding them and
 * letting the user pick clips by name, which loses the authored state machine. This library keeps
 * that state machine here, next to the clips it selects: {@link #compile(ModelDocument)} reads
 * {@code animation_controllers} verbatim, and a {@link Machine} advances through states by
 * evaluating the authored Molang conditions against a caller-supplied {@link MolangContext}.
 *
 * <p>Supported, and therefore reported as evaluated by
 * {@link BbmodelAnimationLibrary#capabilities(ModelDocument)}:
 * <ul>
 *   <li>states, each with an authored animation list and per-clip weight
 *       ({@code "animations": ["a", {"b": 0.5}]});</li>
 *   <li>transitions in either authored shape — an array of {@code {target: condition}} objects, a map,
 *       or a bare state name for an unconditional transition — evaluated in authored order, first
 *       satisfied wins;</li>
 *   <li>an explicit {@code initial_state}, otherwise the first declared state.</li>
 * </ul>
 *
 * <p>Archived but not executed here, and therefore declared as such rather than silently ignored:
 * {@code blend_transition}/{@code blend_via_shortest_path}, {@code sound_effects} and
 * {@code particle_effects} on a state, and {@code on_entry}/{@code on_exit} command lists. A
 * transition whose condition does not compile, or whose target state does not exist, is dropped at
 * compile time; a controller with no reachable state compiles to a {@link Machine} that never moves.
 *
 * <p>Names travel verbatim: this class never invents a state name or a clip name.
 */
public final class BbmodelControllerLibrary {
    /** One clip selected by a state, with the authored weight. */
    public record ClipWeight(String clip, double weight) {
        public ClipWeight {
            if (Objects.requireNonNull(clip).isBlank()) throw new IllegalArgumentException("Blank clip name");
            if (!Double.isFinite(weight) || weight < 0) throw new IllegalArgumentException("Invalid clip weight");
        }
    }
    /** One authored transition; {@code condition} is {@code null} for an unconditional transition. */
    public record Transition(String targetState, String condition) {
        public Transition {
            if (Objects.requireNonNull(targetState).isBlank()) throw new IllegalArgumentException("Blank target state");
        }
    }
    /** One authored state. */
    public record State(String name, List<ClipWeight> animations, List<Transition> transitions) {
        public State {
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Blank state name");
            animations = List.copyOf(animations);
            transitions = List.copyOf(transitions);
        }
    }
    /** One authored controller. */
    public record Controller(String name, String initialState, Map<String, State> states) {
        public Controller {
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Blank controller name");
            if (Objects.requireNonNull(initialState).isBlank()) throw new IllegalArgumentException("Blank initial state");
            states = Collections.unmodifiableMap(new LinkedHashMap<>(states));
            if (!states.containsKey(initialState)) throw new IllegalArgumentException("Initial state is not declared");
        }
    }

    private final Map<String, Controller> controllers;
    private final Map<String, MolangProgram> conditions;

    private BbmodelControllerLibrary(Map<String, Controller> controllers, Map<String, MolangProgram> conditions) {
        this.controllers = controllers;
        this.conditions = conditions;
    }

    /** Compiles every controller archived in {@code document.metadata()}; a static model yields none. */
    public static BbmodelControllerLibrary compile(ModelDocument document) {
        return compile(document, new ScriptBudget(Long.MAX_VALUE, 64, new CancellationToken()));
    }
    /** Compiles with one charged step per controller, so bounded parse work stays on the caller's budget. */
    public static BbmodelControllerLibrary compile(ModelDocument document, ScriptBudget budget) {
        Objects.requireNonNull(document);
        Objects.requireNonNull(budget);
        var controllers = new LinkedHashMap<String, Controller>();
        var conditions = new LinkedHashMap<String, MolangProgram>();
        JsonValue raw = document.metadata().get("animation_controllers");
        if (raw instanceof JsonArray entries) {
            for (JsonValue element : entries.values()) {
                if (!(element instanceof JsonObject controller)) continue;
                String name = string(controller.values().get("name"), "controller_" + controllers.size());
                if (controllers.containsKey(name)) continue;
                budget.step();
                var compiled = compileOne(name, controller, conditions);
                if (compiled != null) controllers.put(name, compiled);
            }
        }
        return new BbmodelControllerLibrary(Collections.unmodifiableMap(controllers),
                Collections.unmodifiableMap(conditions));
    }

    private static Controller compileOne(String name, JsonObject controller, Map<String, MolangProgram> conditions) {
        if (!(controller.values().get("states") instanceof JsonObject rawStates) || rawStates.size() == 0) return null;
        var states = new LinkedHashMap<String, State>();
        for (int index = 0; index < rawStates.size(); index++) {
            String stateName = rawStates.key(index);
            if (!(rawStates.value(index) instanceof JsonObject rawState)) continue;
            var animations = new ArrayList<ClipWeight>();
            readAnimations(rawState.values().get("animations"), animations);
            var transitions = new ArrayList<Transition>();
            readTransitions(rawState.values().get("transitions"), transitions);
            states.put(stateName, new State(stateName, animations, List.copyOf(transitions)));
        }
        if (states.isEmpty()) return null;
        // Drop a transition whose target is not a declared state, or whose condition does not compile.
        for (var entry : states.entrySet()) {
            var kept = new ArrayList<Transition>();
            for (Transition transition : entry.getValue().transitions()) {
                if (!states.containsKey(transition.targetState())) continue;
                if (transition.condition() != null) {
                    try {
                        conditions.putIfAbsent(conditionKey(entry.getKey(), transition.targetState(), transition.condition()),
                                MolangProgram.compile(transition.condition()));
                    } catch (RuntimeException unreadable) {
                        continue;
                    }
                }
                kept.add(transition);
            }
            if (kept.size() != entry.getValue().transitions().size()) {
                states.put(entry.getKey(), new State(entry.getKey(), entry.getValue().animations(), List.copyOf(kept)));
            }
        }
        String initial = string(controller.values().get("initial_state"), "");
        if (initial.isBlank() || !states.containsKey(initial)) initial = states.keySet().iterator().next();
        return new Controller(name, initial, states);
    }
    private static String conditionKey(String from, String to, String condition) {
        return from + '\u0000' + to + '\u0000' + condition;
    }
    private static void readAnimations(JsonValue raw, List<ClipWeight> into) {
        if (raw instanceof JsonString single) {
            if (!single.value().isBlank()) into.add(new ClipWeight(single.value(), 1.0));
            return;
        }
        if (raw instanceof JsonArray list) {
            for (JsonValue entry : list.values()) {
                if (entry instanceof JsonString text) {
                    if (!text.value().isBlank()) into.add(new ClipWeight(text.value(), 1.0));
                } else if (entry instanceof JsonObject weighted) {
                    for (int index = 0; index < weighted.size(); index++) {
                        double weight = weighted.value(index) instanceof JsonNumber number ? number.value() : 1.0;
                        if (weighted.key(index).isBlank()) continue;
                        into.add(new ClipWeight(weighted.key(index), Math.max(0.0, weight)));
                    }
                }
            }
            return;
        }
        if (raw instanceof JsonObject weighted) {
            for (int index = 0; index < weighted.size(); index++) {
                double weight = weighted.value(index) instanceof JsonNumber number ? number.value() : 1.0;
                if (weighted.key(index).isBlank()) continue;
                into.add(new ClipWeight(weighted.key(index), Math.max(0.0, weight)));
            }
        }
    }
    private static void readTransitions(JsonValue raw, List<Transition> into) {
        if (raw instanceof JsonArray list) {
            for (JsonValue entry : list.values()) {
                if (entry instanceof JsonString text) {
                    if (!text.value().isBlank()) into.add(new Transition(text.value(), null));
                } else if (entry instanceof JsonObject object) {
                    collectTransitionObject(object, into);
                }
            }
            return;
        }
        if (raw instanceof JsonObject object) collectTransitionObject(object, into);
    }
    private static void collectTransitionObject(JsonObject object, List<Transition> into) {
        for (int index = 0; index < object.size(); index++) {
            String target = object.key(index);
            if (target.isBlank()) continue;
            JsonValue condition = object.value(index);
            if (condition instanceof JsonString text && !text.value().isBlank()) {
                into.add(new Transition(target, text.value().trim()));
            } else if (condition instanceof JsonNumber number) {
                // A numeric condition is a constant: nonzero always transitions.
                if (number.value() != 0) into.add(new Transition(target, null));
            } else {
                into.add(new Transition(target, null));
            }
        }
    }

    /** Controller names in authored order. */
    public List<String> names() { return controllers.keySet().stream().toList(); }
    public int controllerCount() { return controllers.size(); }
    public boolean contains(String name) { return controllers.containsKey(Objects.requireNonNull(name)); }
    /**
     * Metadata of one controller.
     *
     * @throws IllegalArgumentException when no controller has that name
     */
    public Controller controller(String name) {
        Controller found = controllers.get(Objects.requireNonNull(name));
        if (found == null) throw new IllegalArgumentException("Unknown animation controller: " + name);
        return found;
    }
    /**
     * A fresh machine at the controller's initial state.
     *
     * @throws IllegalArgumentException when no controller has that name
     */
    public Machine machine(String name) { return new Machine(controller(name)); }

    /** One running controller instance; state and selection are the only mutable data. */
    public final class Machine {
        private final Controller controller;
        private String current;
        private List<ClipWeight> selection;

        private Machine(Controller controller) {
            this.controller = controller;
            this.current = controller.initialState();
            this.selection = controller.states().get(current).animations();
        }
        public String controllerName() { return controller.name(); }
        /** Current state name, verbatim as authored. */
        public String state() { return current; }
        /** The clips selected by the current state, with authored weights. */
        public List<ClipWeight> clips() { return selection; }
        /**
         * Evaluates the current state's transitions in authored order.
         *
         * @return {@code true} when a transition fired and the state changed
         */
        public boolean advance(MolangContext context) {
            Objects.requireNonNull(context);
            for (Transition transition : controller.states().get(current).transitions()) {
                boolean satisfied;
                if (transition.condition() == null) {
                    satisfied = true;
                } else {
                    var program = conditions.get(conditionKey(current, transition.targetState(), transition.condition()));
                    if (program == null) continue;
                    double value = program.evaluate(context);
                    satisfied = Double.isFinite(value) && value != 0.0;
                }
                if (satisfied) {
                    current = transition.targetState();
                    selection = controller.states().get(current).animations();
                    return true;
                }
            }
            return false;
        }
        /**
         * Moves to a state the Host names explicitly.
         *
         * @return {@code false} when the state is not declared, leaving the machine unchanged
         */
        public boolean set(String state) {
            var target = controller.states().get(Objects.requireNonNull(state));
            if (target == null) return false;
            current = state;
            selection = target.animations();
            return true;
        }
    }

    private static String string(JsonValue raw, String fallback) {
        return raw instanceof JsonString text ? text.value() : fallback;
    }
}

