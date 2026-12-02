package dev.spm.core.api.skeleton;

/**
 * Policy applied when a requested {@link BoneSemantic} is absent from a target skeleton.
 */
public enum MissingBonePolicy {
    /** Omit tracks targeting the missing semantic bone. */
    SKIP,
    /** Walk anatomical ancestors (e.g. {@code RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM}). */
    FALLBACK_ANCESTOR,
    /** Walk anatomical children (e.g. {@code RIGHT_HAND_LOCATOR -> RIGHT_ITEM}, {@code WAIST -> BODY}). */
    FALLBACK_CHILD,
    /** Fall back to the opposite-side counterpart bone across the YZ plane with mirroring enabled. */
    MIRRORED_COUNTERPART,
    /**
     * Preserve the bone in bind pose (do not retarget onto another bone) when a {@link BoneWeightProbe}
     * reports vertex skin weights on an ancestor bone; otherwise skips. Reserved in 1.3.8 for 1.4.0 skinning.
     */
    KEEP_BIND_IF_WEIGHTED
}
