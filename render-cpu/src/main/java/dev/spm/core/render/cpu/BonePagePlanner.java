package dev.spm.core.render.cpu;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Greedy stable packing. Each submitted primitive is indivisible. */
public final class BonePagePlanner {
    private final PageLimits limits;
    private final List<List<Integer>> pages = new ArrayList<>();
    private final LinkedHashMap<Integer, Integer> local = new LinkedHashMap<>();
    private long entries;

    BonePagePlanner(PageLimits limits) { this.limits = java.util.Objects.requireNonNull(limits); }

    public static PageLayout plan(int bones, PageLimits limits) {
        if (bones < 0) throw new IllegalArgumentException("Negative bone count");
        if (bones > (long) limits.records() * limits.pages() || bones > limits.bytes() / limits.stride())
            throw new UnsupportedOperationException("Palette capacity");
        var planner = new BonePagePlanner(limits);
        for (int i = 0; i < bones; i++) planner.add(List.of(i));
        return planner.finish();
    }

    int add(List<Integer> joints) {
        int extra = 0;
        for (int joint : joints) if (!local.containsKey(joint)) extra++;
        if (joints.size() > limits.records()) throw new UnsupportedOperationException("Primitive exceeds page");
        if (extra > limits.records() - local.size()) flush();
        if (pages.size() >= limits.pages()) throw new UnsupportedOperationException("Page count");
        for (int joint : joints) {
            if (!local.containsKey(joint)) {
                if (++entries > limits.bytes() / limits.stride())
                    throw new UnsupportedOperationException("Palette byte limit");
                local.put(joint, local.size());
            }
        }
        return pages.size();
    }

    int slot(int joint) { return local.get(joint); }

    private void flush() {
        if (!local.isEmpty()) pages.add(List.copyOf(local.keySet()));
        local.clear();
    }

    PageLayout finish() {
        flush();
        return new PageLayout(pages);
    }
}
