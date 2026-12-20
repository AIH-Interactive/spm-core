package dev.spm.core.render.cpu;

import dev.spm.core.api.Skeleton;
import java.util.Arrays;
import java.util.function.IntPredicate;

public final class MeshPartSelection {
    private MeshPartSelection() {}

    /** Reuse the skeleton's validated parent-first traversal, including for unordered input. */
    public static int[] parentFirst(Skeleton skeleton, IntPredicate include) {
        return Arrays.stream(skeleton.evaluationOrder()).filter(include).toArray();
    }

    public static DrawFilter filter(IntPredicate parts, IntPredicate materials, boolean transparent) {
        return (part, material, phase) -> phase == transparent && parts.test(part) && materials.test(material);
    }
}
