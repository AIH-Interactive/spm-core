package dev.spm.core.render.cpu;

import dev.spm.core.api.*;
import java.util.ArrayList;
import java.util.List;

/** Static compilation only. The budget covers temporary compilation credits. */
public final class MeshCompiler {
    private MeshCompiler() {}

    public static CompiledMesh compile(MeshSource source, CompileOptions options,
                                       ResourceBudget budget, CancellationToken token) {
        token.check();
        long bytes = 0;
        for (var section : source.sections()) {
            var mesh = section.mesh();
            bytes = Math.addExact(bytes, 256L + 64L * mesh.vertices().vertexCount() + 640L * mesh.indexCount());
        }
        var ticket = budget.reserve(bytes);
        try {
            var pages = new BonePagePlanner(options.limits());
            var spans = new ArrayList<BoneSpan>();
            var streams = new ArrayList<List<CompiledMesh.Corner>>();
            for (var section : source.sections()) {
                token.check();
                var mesh = section.mesh();
                int[] indices = mesh.indices();
                var stream = new ArrayList<CompiledMesh.Corner>(indices.length);
                int number = streams.size();
                streams.add(stream);
                if (section.skin() instanceof MeshSkin.Weighted weighted &&
                        (weighted.vertexCount() != mesh.vertices().vertexCount() ||
                         weighted.weights().boneCount() != source.boneCount()))
                    throw new IllegalArgumentException("Mismatched skin");
                if (mesh.vertices().vertexCount() == 0) continue;
                SkinWeights skin = section.skin() instanceof MeshSkin.Weighted weighted
                        ? weighted.weights() : SkinWeights.rigid(source.boneCount(), mesh.vertices().boneIndices());
                for (int v = 0; v < skin.vertexCount(); v++) {
                    if (skin.influenceCount(v) > options.maxInfluences())
                        throw new UnsupportedOperationException("Influence count");
                }
                for (int i = 0; i < indices.length; i += 3) {
                    token.check();
                    if (options.indexBits() == 16 && Math.max(indices[i], Math.max(indices[i+1], indices[i+2])) > 65535)
                        throw new UnsupportedOperationException("32-bit indices required");
                    if (options.reverseWinding()) {
                        int swap = indices[i+1];
                        indices[i+1] = indices[i+2];
                        indices[i+2] = swap;
                    }
                    spans.add(SkinBatchPlanner.triangle(pages, skin, indices, i, section, number, stream));
                }
            }
            var result = new CompiledMesh(source, options, pages.finish(), spans, streams);
            token.check();
            return result;
        } finally {
            ticket.close();
        }
    }
}
