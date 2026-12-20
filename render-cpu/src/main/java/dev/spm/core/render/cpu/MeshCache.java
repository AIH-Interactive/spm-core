package dev.spm.core.render.cpu;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ResourceBudget;
import java.util.HashMap;

/** One resource generation per cache. Hosts own the lifetime of returned immutable snapshots. */
public final class MeshCache {
    private final HashMap<CompiledMesh.Key, CompiledMesh> entries = new HashMap<>();
    private long generation;

    public synchronized void reload(long next) {
        if (next <= generation) throw new IllegalArgumentException("Generation must advance");
        entries.clear();
        generation = next;
    }

    public synchronized CompiledMesh get(MeshSource source, CompileOptions options,
                                         ResourceBudget budget, CancellationToken token) {
        token.check();
        if (options.generation() != generation) throw new IllegalStateException("Stale resource");
        var key = new CompiledMesh.Key(source.identity(), options);
        return entries.computeIfAbsent(key, ignored -> MeshCompiler.compile(source, options, budget, token));
    }
}
