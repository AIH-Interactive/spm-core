package dev.spm.core.render.cpu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;

public final class DrawPlanner {
    private DrawPlanner() {}

    public record Options(int minSkippedPercent, boolean shaderHidesInvisible, boolean merge) {
        public Options {
            if (minSkippedPercent < 0 || minSkippedPercent > 100)
                throw new IllegalArgumentException("Invalid skip threshold");
        }
    }

    public static DrawPlan plan(CompiledMesh mesh, IntPredicate visible, DrawFilter filter, Options options) {
        return plan(mesh.spans(), visible, filter, options);
    }

    /** Input is a non-overlapping stream in section and index order. */
    public static DrawPlan plan(List<BoneSpan> spans, IntPredicate visible, DrawFilter filter, Options options) {
        var all = new ArrayList<DrawCommand>();
        var shown = new ArrayList<DrawCommand>();
        long total = 0, skipped = 0;
        DrawCommand previous = null;
        for (BoneSpan span : spans) {
            DrawCommand c = span.range();
            if (previous != null && (c.section() < previous.section() ||
                    c.section() == previous.section() && c.firstIndex() < previous.firstIndex() + previous.indexCount()))
                throw new IllegalArgumentException("Overlapping or unordered ranges");
            previous = c;
            if (!filter.include(c.part(), c.material(), c.transparent())) continue;
            total += c.indexCount();
            if (options.shaderHidesInvisible()) append(all, c, options.merge());
            boolean keep = false;
            for (int bone : span.joints()) keep |= visible.test(bone);
            if (keep) append(shown, c, options.merge());
            else skipped += c.indexCount();
        }
        boolean retain = options.shaderHidesInvisible() && skipped < total &&
                skipped * 100 < total * options.minSkippedPercent();
        return new DrawPlan(retain ? all : shown);
    }

    private static void append(ArrayList<DrawCommand> out, DrawCommand c, boolean merge) {
        if (merge && !out.isEmpty()) {
            int last = out.size() - 1;
            DrawCommand p = out.get(last);
            if (p.firstIndex() + p.indexCount() == c.firstIndex() && p.section() == c.section()
                    && p.page() == c.page() && p.state() == c.state() && p.material() == c.material()
                    && p.part() == c.part() && p.transparent() == c.transparent()) {
                out.set(last, p.resize(Math.addExact(p.indexCount(), c.indexCount())));
                return;
            }
        }
        out.add(c);
    }
}
