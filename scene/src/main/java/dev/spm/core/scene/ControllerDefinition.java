package dev.spm.core.scene;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable bounded Bedrock-style graph. Declaration order decides the first matching transition. */
public record ControllerDefinition(String initialState, Map<String, AnimationClip> clips, Map<String, State> states) {
    public record ClipBinding(String clip, MolangProgram weight) {
        public ClipBinding { Objects.requireNonNull(clip); Objects.requireNonNull(weight); }
    }
    public record Transition(String target, MolangProgram condition) {
        public Transition { Objects.requireNonNull(target); Objects.requireNonNull(condition); }
    }
    /**
     * One authored blend-curve control point. {@code time} is in seconds from the transition start and
     * {@code weight} is the <em>source</em> (state being left) weight, exactly the value YSM stores in
     * {@code blend_transitions}. The entering state's weight is {@code 1 - weight}.
     */
    public record BlendPoint(double time, double weight) {
        public BlendPoint {
            if (!Double.isFinite(time) || time < 0 || time > 60) {
                throw new IllegalArgumentException("Blend curve time must be 0..60 seconds");
            }
            if (!Double.isFinite(weight) || weight < 0 || weight > 1) {
                throw new IllegalArgumentException("Blend curve weight must be 0..1");
            }
        }
    }
    /**
     * Controller state. {@code blendSeconds} is the authored scalar {@code blend_transition} (seconds);
     * {@code blendCurve} is the authored {@code blend_transitions} point curve. The two are mutually
     * exclusive on the v3 wire, so a real package never carries both: a curve with at least two points
     * governs the transition, otherwise the scalar does, which reproduces the original
     * {@code points.size() < 2 -> LinearBlendTransition(0)} fallback for wire input.
     */
    public record State(List<ClipBinding> animations, List<Transition> transitions,
                        List<MolangProgram> onEntry, List<MolangProgram> onExit, double blendSeconds,
                        List<BlendPoint> blendCurve) {
        public State {
            if (animations.size() > 64 || transitions.size() > 128 || onEntry.size() > 128 || onExit.size() > 128) {
                throw new IllegalArgumentException("State exceeds animation/transition/script bounds");
            }
            if (!Double.isFinite(blendSeconds) || blendSeconds < 0 || blendSeconds > 60) {
                throw new IllegalArgumentException("Blend duration must be 0..60 seconds");
            }
            Objects.requireNonNull(blendCurve);
            if (blendCurve.size() > 64) throw new IllegalArgumentException("At most 64 blend curve points");
            double previous = Double.NEGATIVE_INFINITY;
            for (BlendPoint point : blendCurve) {
                if (point.time() <= previous) throw new IllegalArgumentException("Blend curve times must strictly increase");
                previous = point.time();
            }
            animations = List.copyOf(animations);
            transitions = List.copyOf(transitions);
            onEntry = List.copyOf(onEntry);
            onExit = List.copyOf(onExit);
            blendCurve = List.copyOf(blendCurve);
        }
        /** Scalar-only state, with no authored curve. */
        public State(List<ClipBinding> animations, List<Transition> transitions,
                     List<MolangProgram> onEntry, List<MolangProgram> onExit, double blendSeconds) {
            this(animations, transitions, onEntry, onExit, blendSeconds, List.of());
        }
        /** Authored transition length in seconds; a two-point-or-longer curve reports its last point. */
        public double blendDurationSeconds() {
            return blendCurve.size() < 2 ? blendSeconds : blendCurve.get(blendCurve.size() - 1).time();
        }
        /**
         * Weight of the entering state at {@code elapsedSeconds}, replicating YSM
         * {@code SegmentedBlendTransition}: piecewise-linear over the authored points with the value
         * held before the first point, then inverted because the curve records the outgoing weight.
         * The transition itself ends at the last point — YSM leaves {@code BEGINNING_TRANSITION} as
         * soon as the elapsed time reaches {@code length()}, so the entering state is fully weighted
         * from there on even when the authored curve does not end at zero. Falls back to the linear
         * scalar ramp when no curve governs.
         */
        public double blendTargetWeight(double elapsedSeconds) {
            if (blendCurve.size() < 2) {
                return blendSeconds <= 0 ? 1 : clampWeight(elapsedSeconds / blendSeconds);
            }
            double duration = blendCurve.get(blendCurve.size() - 1).time();
            if (duration <= 0 || elapsedSeconds >= duration) return 1;
            return clampWeight(1 - curveSourceWeight(elapsedSeconds));
        }
        private double curveSourceWeight(double elapsedSeconds) {
            BlendPoint first = blendCurve.get(0);
            if (elapsedSeconds <= first.time()) return first.weight();
            BlendPoint last = blendCurve.get(blendCurve.size() - 1);
            if (elapsedSeconds >= last.time()) return last.weight();
            for (int index = 1; index < blendCurve.size(); index++) {
                BlendPoint right = blendCurve.get(index);
                if (elapsedSeconds > right.time()) continue;
                BlendPoint left = blendCurve.get(index - 1);
                double span = right.time() - left.time();
                double progress = span <= 0 ? 1 : (elapsedSeconds - left.time()) / span;
                return left.weight() + (right.weight() - left.weight()) * progress;
            }
            return last.weight();
        }
        private static double clampWeight(double value) {
            return value <= 0 ? 0 : Math.min(value, 1);
        }
    }
    public ControllerDefinition {
        Objects.requireNonNull(initialState);
        if (clips.size() > 4096 || states.isEmpty() || states.size() > 1024) {
            throw new IllegalArgumentException("Controller requires 1..1024 states and at most 4096 clips");
        }
        clips = Map.copyOf(clips);
        states = Map.copyOf(states);
        if (!states.containsKey(initialState)) throw new IllegalArgumentException("Missing initial state: " + initialState);
        int transitionCount = 0;
        for (State state : states.values()) {
            transitionCount += state.transitions.size();
            for (Transition transition : state.transitions) {
                if (!states.containsKey(transition.target)) throw new IllegalArgumentException("Missing transition state: " + transition.target);
            }
            for (ClipBinding animation : state.animations) {
                if (!clips.containsKey(animation.clip)) throw new IllegalArgumentException("Missing controller clip: " + animation.clip);
            }
        }
        if (transitionCount > 8192) throw new IllegalArgumentException("At most 8192 controller transitions");
    }
}
