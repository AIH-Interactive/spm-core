package dev.spm.core.render.cpu;

import java.util.List;

/** Dense local-to-global palettes, in primitive submission order. */
public record PageLayout(List<List<Integer>> palettes) {
    public PageLayout {
        palettes = palettes.stream().map(List::copyOf).toList();
    }
}
