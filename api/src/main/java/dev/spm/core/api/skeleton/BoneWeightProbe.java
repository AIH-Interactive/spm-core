package dev.spm.core.api.skeleton;

/**
 * Optional query interface for checking whether a skeleton bone carries vertex skin weights.
 *
 * <p>Introduced as a contract in spm-core 1.3.8; weighted-skin implementations arrive in 1.4.0.
 * Callers without skin weight data pass {@code null} or {@link #NONE}.</p>
 */
@FunctionalInterface
public interface BoneWeightProbe {
    /** Empty probe that reports every bone as unweighted. */
    BoneWeightProbe NONE = boneName -> false;

    /**
     * Checks whether the named bone has non-zero skinning vertex weight influence.
     *
     * @param boneName actual bone name in the target skeleton
     * @return {@code true} if the bone carries skinning weights
     */
    boolean isWeighted(String boneName);
}
