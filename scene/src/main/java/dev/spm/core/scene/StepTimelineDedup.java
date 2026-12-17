package dev.spm.core.scene;

import java.util.IdentityHashMap;

/**
 * Per-pulse timeline event deduplicator shared across all controller slots of a single 60 Hz step
 * inside {@link CodedAnimationCollection}.
 *
 * <p>When multiple controller slots (or duplicate clip listings inside a JSON controller state)
 * play the same clip during the same step, executing its timeline instructions more than once
 * multiplies CPU cost and double-integrates entity-level {@code v.*} physics. Each slot/listing
 * opens a distinct invocation via {@link #beginInvocation()}; the first invocation to hit a given
 * {@link PoseAnimationLibrary.Event} executes it, while subsequent invocations in the same step
 * reuse the already-updated entity variables and effects. A single high-speed slot cycling the
 * same clip multiple times within one step keeps the same invocation id and is unaffected.</p>
 */
final class StepTimelineDedup {
    private static final int INLINE_CAPACITY = 4;
    private int currentInvocation;
    private int inlineSize;
    private PoseAnimationLibrary.Event e0, e1, e2, e3;
    private int inv0, inv1, inv2, inv3;
    private IdentityHashMap<PoseAnimationLibrary.Event, Integer> overflow;

    void beginInvocation() {
        currentInvocation++;
    }

    boolean claim(PoseAnimationLibrary.Event event) {
        if (event == null) return true;
        int inv = currentInvocation;
        int n = inlineSize;
        if (n > 0) {
            if (e0 == event) return inv0 == inv;
            if (n > 1) {
                if (e1 == event) return inv1 == inv;
                if (n > 2) {
                    if (e2 == event) return inv2 == inv;
                    if (n > 3 && e3 == event) return inv3 == inv;
                }
            }
        }
        if (n < INLINE_CAPACITY) {
            switch (n) {
                case 0 -> { e0 = event; inv0 = inv; }
                case 1 -> { e1 = event; inv1 = inv; }
                case 2 -> { e2 = event; inv2 = inv; }
                default -> { e3 = event; inv3 = inv; }
            }
            inlineSize = n + 1;
            return true;
        }
        if (overflow == null) {
            overflow = new IdentityHashMap<>(16);
        }
        Integer existing = overflow.putIfAbsent(event, inv);
        return existing == null || existing == inv;
    }

    /** Opaque savepoint for rolling back event claims made by an abandoned program. */
    static final class State {
        private int invocation, size, inv0, inv1, inv2, inv3;
        private PoseAnimationLibrary.Event e0, e1, e2, e3;
        private IdentityHashMap<PoseAnimationLibrary.Event, Integer> overflow;
        State() { }
        void capture(StepTimelineDedup source) {
            invocation = source.currentInvocation; size = source.inlineSize;
            e0 = source.e0; e1 = source.e1; e2 = source.e2; e3 = source.e3;
            inv0 = source.inv0; inv1 = source.inv1; inv2 = source.inv2; inv3 = source.inv3;
            if (source.overflow == null || source.overflow.isEmpty()) {
                if (overflow != null) overflow.clear();
            } else {
                if (overflow == null) overflow = new IdentityHashMap<>(source.overflow.size() * 2);
                else overflow.clear();
                overflow.putAll(source.overflow);
            }
        }
    }
    State save() {
        State s = new State();
        s.capture(this);
        return s;
    }
    void restore(State state) {
        if (state == null) return;
        currentInvocation = state.invocation; inlineSize = state.size;
        e0 = state.e0; e1 = state.e1; e2 = state.e2; e3 = state.e3;
        inv0 = state.inv0; inv1 = state.inv1; inv2 = state.inv2; inv3 = state.inv3;
        if (state.overflow == null || state.overflow.isEmpty()) {
            if (overflow != null) overflow.clear();
        } else {
            if (overflow == null) overflow = new IdentityHashMap<>(state.overflow.size() * 2);
            else overflow.clear();
            overflow.putAll(state.overflow);
        }
    }
}
