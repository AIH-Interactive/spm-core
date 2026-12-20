package dev.spm.core.render.cpu;

import dev.spm.core.api.*;
import java.util.List;
import java.util.Objects;

/** Normalized ModelDocument conventions. Each section has its own vertex and index stream. */
public record MeshSource(String identity, int boneCount, List<Section> sections) {
    public MeshSource {
        if (identity.isBlank() || boneCount < 0) throw new IllegalArgumentException("Invalid mesh identity");
        sections = List.copyOf(sections);
    }

    public record Section(ModelDocument.Mesh mesh, MeshSkin skin, int part, int state, boolean transparent) {
        public Section {
            Objects.requireNonNull(mesh);
            Objects.requireNonNull(skin);
            if (part < 0) throw new IllegalArgumentException("Negative part");
        }
    }

    public static MeshSource fromDocument(ModelDocument document) {
        return fromDocument(document, SkinningRig.rigid(document));
    }

    public static MeshSource fromDocument(ModelDocument document, SkinningRig rig) {
        return new MeshSource(document.identity(), document.skeleton().boneCount(),
                document.meshes().stream().map(m -> new Section(m, rig.skin(m.name()), 0, 0, false)).toList());
    }
}
