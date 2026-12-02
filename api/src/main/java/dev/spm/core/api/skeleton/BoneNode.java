package dev.spm.core.api.skeleton;

import java.util.Objects;

/**
 * Lightweight immutable descriptor of a bone used when resolving a {@link SkeletonBinding}.
 *
 * @param name       actual bone name in the model skeleton (non-null, non-blank)
 * @param parentName actual parent bone name, or {@code null} for root bones
 * @param pivotX     model-space pivot X coordinate (used to derive geometric side via signum)
 */
public record BoneNode(String name, String parentName, float pivotX) {
    public BoneNode {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Bone name must not be blank");
        }
        if (parentName != null && parentName.isBlank()) {
            parentName = null;
        }
        if (!Float.isFinite(pivotX)) {
            throw new IllegalArgumentException("Bone pivotX must be finite");
        }
    }

    /** Convenience constructor for a bone without parent metadata. */
    public BoneNode(String name, float pivotX) {
        this(name, null, pivotX);
    }
}
