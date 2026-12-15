package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ResourceBudget;
import java.io.IOException;
import java.util.Set;

/** Bounded access to chunk stored representations and verified logical content. */
public interface ChunkDataSource {
    Set<String> chunkTypes();
    ChunkInfo descriptor(String type);
    byte[] storedBytes(String type) throws IOException;
    VerifiedPayload readLogical(String type, DecodePolicy policy, ResourceBudget budget, CancellationToken token)
            throws IOException;
}
