package dev.spm.core.scene.program;

import java.util.List;
import java.util.Objects;

/**
 * One animation controller as the program analyzer sees it: names and expression sources only.
 *
 * <p>{@code initialState} is normalised to {@code "default"} when absent, exactly as the host
 * controller spec does, because the activation proof compares it with state names.
 */
public record ProgramControllerInput(String controllerName, String initialState, List<StateInput> states) {

    public ProgramControllerInput {
        Objects.requireNonNull(controllerName, "controllerName");
        initialState = (initialState == null || initialState.isEmpty()) ? "default" : initialState;
        Objects.requireNonNull(states, "states");
        for (StateInput state : states) {
            Objects.requireNonNull(state, "state");
        }
        states = List.copyOf(states);
    }

    /**
     * One controller state. {@code referencedClips} is advisory metadata for adapters; the
     * analyzer reads {@link #blendWeights()} because the activation proof also needs the weight
     * expression.
     */
    public record StateInput(
            String name,
            List<String> onEntry,
            List<String> onExit,
            List<BlendWeight> blendWeights,
            List<Transition> transitions,
            List<String> referencedClips) {

        public StateInput {
            Objects.requireNonNull(name, "name");
            onEntry = strings(onEntry, "onEntry");
            onExit = strings(onExit, "onExit");
            Objects.requireNonNull(blendWeights, "blendWeights");
            for (BlendWeight weight : blendWeights) {
                Objects.requireNonNull(weight, "blendWeight");
            }
            blendWeights = List.copyOf(blendWeights);
            Objects.requireNonNull(transitions, "transitions");
            for (Transition transition : transitions) {
                Objects.requireNonNull(transition, "transition");
            }
            transitions = List.copyOf(transitions);
            referencedClips = strings(referencedClips, "referencedClips");
        }
    }

    /** A state's blend entry; {@code weight} is absent when the authored weight is a constant 1. */
    public record BlendWeight(String animationName, String weight) {
        public BlendWeight {
            Objects.requireNonNull(animationName, "animationName");
        }
    }

    /** A state transition; {@code condition} is absent when the transition is unconditional. */
    public record Transition(String targetState, String condition) {
        public Transition {
            Objects.requireNonNull(targetState, "targetState");
        }
    }

    private static List<String> strings(List<String> values, String name) {
        Objects.requireNonNull(values, name);
        for (String value : values) {
            Objects.requireNonNull(value, name + " element");
        }
        return List.copyOf(values);
    }
}
