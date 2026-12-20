package dev.spm.core.render.cpu;

import java.util.Objects;

/** Resource and material revisions must change when their source data changes. */
public record CompileOptions(long generation, long materialRevision, PageLimits limits,
                             int indexBits, int maxInfluences, boolean reverseWinding) {
    public CompileOptions {
        Objects.requireNonNull(limits);
        if (generation < 0 || materialRevision < 0 || indexBits != 16 && indexBits != 32 ||
                maxInfluences < 1 || maxInfluences > 4) throw new IllegalArgumentException("Invalid options");
    }
}
