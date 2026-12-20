package dev.spm.core.render.cpu;

import java.util.List;

/** Corner bindings follow the compiled index order. Original streams retain UVs, normals and bounds. */
public final class CompiledMesh {
    public record Key(String identity, CompileOptions options) {}
    public record Influence(int slot, float weight) {}
    public record Corner(int vertex, List<Influence> influences) {
        public Corner { influences = List.copyOf(influences); }
    }

    private final Key key;
    private final MeshSource source;
    private final PageLayout layout;
    private final List<BoneSpan> spans;
    private final List<List<Corner>> corners;

    CompiledMesh(MeshSource source, CompileOptions options, PageLayout layout,
                 List<BoneSpan> spans, List<List<Corner>> corners) {
        this.key = new Key(source.identity(), options);
        this.source = source;
        this.layout = layout;
        this.spans = List.copyOf(spans);
        this.corners = corners.stream().map(List::copyOf).toList();
    }

    public Key key() { return key; }
    public MeshSource source() { return source; }
    public PageLayout layout() { return layout; }
    public List<BoneSpan> spans() { return spans; }
    public List<Corner> corners(int section) { return corners.get(section); }
}
