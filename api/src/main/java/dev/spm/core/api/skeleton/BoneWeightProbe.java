package dev.spm.core.api.skeleton;

import dev.spm.core.api.MeshSkin;
import dev.spm.core.api.ModelAsset;
import dev.spm.core.api.Skeleton;
import dev.spm.core.api.SkinWeights;
import dev.spm.core.api.SkinningRig;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Optional query interface for checking whether a skeleton bone carries vertex skin weights.
 *
 * <p>Callers with skinning data construct a real probe via {@link #fromModelAsset(ModelAsset)},
 * {@link #fromSkinningRig(Skeleton, SkinningRig)}, or {@link #fromBoneNames(Collection)}. Callers
 * without skin weight data pass {@code null} or {@link #NONE}.</p>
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

    /**
     * Builds a probe backed by an immutable set of weighted bone names.
     */
    static BoneWeightProbe fromBoneNames(Collection<String> boneNames) {
        if (boneNames == null || boneNames.isEmpty()) return NONE;
        Set<String> weighted = Set.copyOf(boneNames);
        return boneName -> boneName != null && weighted.contains(boneName);
    }

    /**
     * Builds a real probe from a {@link Skeleton} and its {@link SkinningRig}: every bone index
     * referenced with a non-zero influence weight by any {@link MeshSkin.Weighted} mesh is marked
     * weighted.
     */
    static BoneWeightProbe fromSkinningRig(Skeleton skeleton, SkinningRig rig) {
        Objects.requireNonNull(skeleton, "skeleton");
        if (rig == null || !rig.hasWeights()) return NONE;
        int boneCount = skeleton.boneCount();
        boolean[] weightedFlags = new boolean[boneCount];
        boolean any = false;
        for (String meshName : rig.weightedMeshes()) {
            MeshSkin skin = rig.skin(meshName);
            if (!(skin instanceof MeshSkin.Weighted weighted)) continue;
            SkinWeights weights = weighted.weights();
            if (weights.boneCount() != boneCount) {
                throw new IllegalArgumentException("SkinWeights bone count does not match skeleton");
            }
            for (int v = 0, vc = weights.vertexCount(); v < vc; v++) {
                for (int slot = 0, used = weights.influenceCount(v); slot < used; slot++) {
                    if (weights.weight(v, slot) > 0.0f) {
                        int bone = weights.boneIndex(v, slot);
                        if (!weightedFlags[bone]) {
                            weightedFlags[bone] = true;
                            any = true;
                        }
                    }
                }
            }
        }
        if (!any) return NONE;
        List<String> names = skeleton.names();
        Set<String> weightedNames = new HashSet<>();
        for (int b = 0; b < boneCount; b++) {
            if (weightedFlags[b]) {
                weightedNames.add(names.get(b));
            }
        }
        return fromBoneNames(weightedNames);
    }

    /**
     * Builds a probe from a {@link ModelAsset}, returning {@link #NONE} when the asset has no
     * weighted skinning rig.
     */
    public static BoneWeightProbe fromModelAsset(ModelAsset asset) {
        if (asset == null) return NONE;
        SkinningRig rig = asset.skinningRig().orElse(null);
        return rig == null ? NONE : fromSkinningRig(asset.document().skeleton(), rig);
    }
}
