package dev.spm.core.scene;

import java.util.Map;

/**
 * Entity-scoped Molang {@code v.*} storage that several scene owners of the same entity can share.
 * <p>
 * The reference runtime keeps script variables one level above the controller: {@code AnimationProcessor}
 * owns a single {@code MolangMemory} for the whole animatable entity
 * ({@code AnimationProcessor.java:44}) and every controller it ticks is evaluated through one
 * {@code MolangContext} built from it ({@code AnimationProcessor.java:58-62,75-83}), while
 * {@code MolangContext.scopedStorage()} returns exactly that memory
 * ({@code MolangContext.java:141-144}) and {@code v}/{@code variable} binds to it
 * ({@code ScopedVariableBinding.java:34-42}). Writing {@code v.x} in one controller is therefore
 * visible to every other controller of the same entity; {@code AnimationProcessor.clearModel()}
 * (line 209-217) is the entity-level reset, not a per-controller one.
 * <p>
 * {@code c.*} is deliberately <em>not</em> shared: it lives in {@code AnimationContext}, which each
 * {@code AnimationPlayer} — that is, each controller animation slot — owns
 * ({@code AnimationContext.java:12,34-48}, {@code AnimationPlayer.java:47}). This class only carries
 * {@code v.*}.
 * <p>
 * Default behaviour is unchanged: a controller built without a scope keeps its own private storage.
 * Passing the same instance to the owners of one entity reproduces the reference sharing, and each
 * owner still commits its variables transactionally — a failed or cancelled frame publishes nothing.
 * Molang physics springs stay owner-private, because a shared spring would advance once per owner
 * per frame.
 * <p>
 * Contract: an owner reads the namespace when its {@code evaluate} starts and publishes the complete
 * committed namespace when it succeeds, so owners of one entity must be evaluated one after another
 * on the same thread — exactly the serial order the reference uses inside one tick. The scope does
 * not merge two writers that overlap in time.
 */
public final class MolangVariableScope {
    private final VarStore layoutTemplate;
    private VarStore store;
    private Map<String, MolangValue> cachedVariables = Map.of();

    public MolangVariableScope() {
        this(VarStore.EMPTY);
    }

    MolangVariableScope(VarStore layoutTemplate) {
        this.layoutTemplate = layoutTemplate == null ? VarStore.EMPTY : layoutTemplate.freezeCopy();
        this.store = this.layoutTemplate;
    }

    /** Immutable snapshot of the committed shared variables. */
    public synchronized Map<String, MolangValue> variables() {
        if (cachedVariables == null) {
            cachedVariables = store.toTypedMap();
        }
        return cachedVariables;
    }

    /** Frozen variable store snapshot for zero-copy frame handoff within the same entity. */
    synchronized VarStore store() { return store; }

    /** Drops every shared variable; the entity-level equivalent of the reference model reset. */
    public synchronized void clear() { store = layoutTemplate; cachedVariables = Map.of(); }

    /** Publishes one owner's committed snapshot; the snapshot is already immutable and defensive. */
    synchronized void publish(VarStore next) { store = next.freezeCopy(); cachedVariables = null; }

    /** Publishes one owner's committed snapshot; the snapshot is already immutable and defensive. */
    synchronized void publish(Map<String, MolangValue> next) {
        Map<String, MolangValue> copy = Map.copyOf(next);
        if (copy.isEmpty()) {
            store = layoutTemplate;
        } else if (layoutTemplate.isEmpty() && layoutTemplate != VarStore.EMPTY) {
            VarStore working = layoutTemplate.mutableCopy();
            copy.forEach((k, v) -> {
                String normalized = k.toLowerCase(java.util.Locale.ROOT);
                int hash = VarStore.mixHash(normalized);
                if (v instanceof MolangValue.NumberValue nv) {
                    working.setSimpleNumberSlot(normalized, hash, nv.value());
                } else if (v != MolangValue.Missing.INSTANCE) {
                    working.setSimpleValueSlot(normalized, hash, v,
                            new ScriptBudget(4096, 16, new dev.spm.core.api.CancellationToken()));
                }
            });
            store = working.freezeCopy();
        } else {
            store = VarStore.fromFrozenTypedMap(copy);
        }
        cachedVariables = copy;
    }

    /** Seeds or restores shared variables, for a host that persists them across sessions. */
    public synchronized void restore(Map<String, MolangValue> next) { publish(next); }
}
