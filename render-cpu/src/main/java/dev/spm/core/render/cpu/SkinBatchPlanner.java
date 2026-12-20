package dev.spm.core.render.cpu;

import dev.spm.core.api.SkinWeights;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

final class SkinBatchPlanner {
    private SkinBatchPlanner() {}

    static BoneSpan triangle(BonePagePlanner pages, SkinWeights skin, int[] indices, int first,
                             MeshSource.Section section, int number, List<CompiledMesh.Corner> out) {
        var bones = new LinkedHashSet<Integer>();
        for (int i = first; i < first + 3; i++) {
            int vertex = indices[i];
            for (int j = 0; j < skin.influenceCount(vertex); j++) bones.add(skin.boneIndex(vertex, j));
        }
        var joints = List.copyOf(bones);
        int page = pages.add(joints);
        for (int i = first; i < first + 3; i++) {
            int vertex = indices[i];
            var weights = new ArrayList<CompiledMesh.Influence>(skin.influenceCount(vertex));
            for (int j = 0; j < skin.influenceCount(vertex); j++) {
                weights.add(new CompiledMesh.Influence(pages.slot(skin.boneIndex(vertex, j)), skin.weight(vertex, j)));
            }
            out.add(new CompiledMesh.Corner(vertex, weights));
        }
        return new BoneSpan(new DrawCommand(number, page, section.mesh().materialIndex(), section.part(),
                section.state(), section.transparent(), first, 3), joints);
    }
}
