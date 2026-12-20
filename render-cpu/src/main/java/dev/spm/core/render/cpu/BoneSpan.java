package dev.spm.core.render.cpu;

import java.util.List;

/** A mixed primitive survives if any influencing joint is visible. */
public record BoneSpan(DrawCommand range, List<Integer> joints) {
    public BoneSpan {
        java.util.Objects.requireNonNull(range);
        joints = List.copyOf(joints);
        if (joints.isEmpty() || joints.stream().anyMatch(i -> i < 0))
            throw new IllegalArgumentException("Invalid joints");
    }
}
