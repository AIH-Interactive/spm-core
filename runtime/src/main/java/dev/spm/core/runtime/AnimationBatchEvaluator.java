package dev.spm.core.runtime;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.scene.CodedAnimationCollection;
import dev.spm.core.scene.CodedPoseFrame;
import dev.spm.core.scene.MolangVariableScope;
import dev.spm.core.scene.SceneInputs;
import dev.spm.core.scene.ScriptBudget;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Thread-safe batch evaluation entry point for multi-entity / multiplayer lobby scenes.
 *
 * <p>The caller owns the {@link Executor}; Core guarantees:</p>
 * <ul>
 *   <li>Each entity task receives its own isolated {@link ScriptBudget} (never shared across
 *       threads) and releases its {@code ThreadLocal} lease/depth state in a {@code finally}
 *       block so pooled worker threads retain zero stranded steps or thread-local garbage.</li>
 *   <li>Per-entity {@link MolangVariableScope} / {@code VarStore} isolation is verified before
 *       parallel fan-out: if any two tasks share a {@link CodedAnimationCollection} or
 *       {@link MolangVariableScope}, the batch falls back to deterministic serial execution.</li>
 *   <li>Results are returned in exact input order and are bit-for-bit identical to single-threaded
 *       serial evaluation.</li>
 * </ul>
 */
public final class AnimationBatchEvaluator {
    public static final long DEFAULT_MAX_STEPS = 4_000_000L;
    public static final int DEFAULT_MAX_DEPTH = 128;

    private AnimationBatchEvaluator() { }

    /** One entity evaluation request inside a batch. */
    public record Task(
            CodedAnimationCollection collection,
            long frameId,
            long nowNanos,
            SceneInputs inputs,
            long maxSteps,
            int maxDepth,
            CancellationToken cancellation) {

        public Task {
            Objects.requireNonNull(collection, "collection");
            Objects.requireNonNull(inputs, "inputs");
            if (maxSteps < 0 || maxDepth < 1 || maxDepth > 256) {
                throw new IllegalArgumentException("Invalid ScriptBudget limits");
            }
            cancellation = cancellation == null ? new CancellationToken() : cancellation;
        }

        public static Task of(
                CodedAnimationCollection collection,
                long frameId,
                long nowNanos,
                SceneInputs inputs) {
            return new Task(collection, frameId, nowNanos, inputs,
                    DEFAULT_MAX_STEPS, DEFAULT_MAX_DEPTH, new CancellationToken());
        }
    }

    /** Per-entity evaluation outcome, preserving either the resulting frame or the thrown failure. */
    public record Result(CodedPoseFrame frame, long remainingSteps, RuntimeException failure) {
        public boolean succeeded() {
            return failure == null && frame != null;
        }

        public CodedPoseFrame orThrow() {
            if (failure != null) throw failure;
            return frame;
        }
    }

    /** Evaluates all tasks serially on the calling thread. */
    public static List<Result> evaluateBatch(List<Task> tasks) {
        return evaluateBatch(tasks, null);
    }

    /**
     * Evaluates all tasks, fanning out across {@code executor} when safe and beneficial.
     *
     * @param tasks    ordered list of per-entity evaluation tasks
     * @param executor caller-owned thread pool, or {@code null} for serial evaluation
     * @return immutable list of {@link Result}s in exact input order
     */
    public static List<Result> evaluateBatch(List<Task> tasks, Executor executor) {
        Objects.requireNonNull(tasks, "tasks");
        int n = tasks.size();
        if (n == 0) return List.of();
        for (int i = 0; i < n; i++) {
            Objects.requireNonNull(tasks.get(i), "task[" + i + "]");
        }
        if (executor == null || n == 1 || !areTasksIsolated(tasks)) {
            List<Result> results = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                results.add(runSingle(tasks.get(i)));
            }
            return Collections.unmodifiableList(results);
        }

        List<CompletableFuture<Result>> futures = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            final Task task = tasks.get(i);
            futures.add(CompletableFuture.supplyAsync(() -> runSingle(task), executor));
        }
        List<Result> results = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            results.add(futures.get(i).join());
        }
        return Collections.unmodifiableList(results);
    }

    /**
     * Checks that no two tasks in the batch share a {@link CodedAnimationCollection} or a
     * non-null {@link MolangVariableScope}, and that no task supplies dynamic host callbacks.
     */
    public static boolean areTasksIsolated(List<Task> tasks) {
        Set<CodedAnimationCollection> seenCollections = Collections.newSetFromMap(new IdentityHashMap<>(tasks.size()));
        Set<MolangVariableScope> seenScopes = Collections.newSetFromMap(new IdentityHashMap<>(tasks.size()));
        for (Task task : tasks) {
            if (!seenCollections.add(task.collection())) {
                return false;
            }
            MolangVariableScope scope = task.collection().variableScope();
            if (scope != null && !seenScopes.add(scope)) {
                return false;
            }
            if (!task.inputs().bindings().dynamicCalls().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static Result runSingle(Task task) {
        ScriptBudget budget = new ScriptBudget(task.maxSteps(), task.maxDepth(), task.cancellation());
        try {
            CodedPoseFrame frame = task.collection().evaluate(
                    task.frameId(), task.nowNanos(), task.inputs(), budget);
            long remaining = budget.remainingSteps();
            return new Result(frame, remaining, null);
        } catch (RuntimeException failure) {
            long remaining = budget.remainingSteps();
            return new Result(null, remaining, failure);
        } finally {
            budget.releaseThreadState();
        }
    }
}
