package dev.spm.core.api.skeleton;

import dev.spm.core.api.Skeleton;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable resolution of a model skeleton mapping {@link BoneSemantic} roles to actual bone names
 * along with per-bone geometric side ({@code signum(pivotX)}) and fallback diagnostics.
 *
 * <p>Side {@code 0.0f} (midline or unknown) is always treated as "do not mirror" by
 * {@link #mirrorsPresetBone(String, String)}.</p>
 */
public final class SkeletonBinding {

    /** Empty binding with no mapped bones or side information. */
    public static final SkeletonBinding EMPTY = new SkeletonBinding(
            Map.of(), Map.of(), Map.of(), List.of(), BoneWeightProbe.NONE);

    private static final List<BoneSemantic> RIGHT_LOCATOR_CHAIN = List.of(
            BoneSemantic.RIGHT_HAND_LOCATOR,
            BoneSemantic.RIGHT_HAND,
            BoneSemantic.RIGHT_FOREARM,
            BoneSemantic.RIGHT_UPPER_ARM);

    private static final List<BoneSemantic> LEFT_LOCATOR_CHAIN = List.of(
            BoneSemantic.LEFT_HAND_LOCATOR,
            BoneSemantic.LEFT_HAND,
            BoneSemantic.LEFT_FOREARM,
            BoneSemantic.LEFT_UPPER_ARM);

    private static final List<BoneSemantic> RIGHT_ITEM_CHAIN = List.of(
            BoneSemantic.RIGHT_ITEM,
            BoneSemantic.RIGHT_HAND_LOCATOR,
            BoneSemantic.RIGHT_HAND,
            BoneSemantic.RIGHT_FOREARM,
            BoneSemantic.RIGHT_UPPER_ARM);

    private static final List<BoneSemantic> LEFT_ITEM_CHAIN = List.of(
            BoneSemantic.LEFT_ITEM,
            BoneSemantic.LEFT_HAND_LOCATOR,
            BoneSemantic.LEFT_HAND,
            BoneSemantic.LEFT_FOREARM,
            BoneSemantic.LEFT_UPPER_ARM);

    /**
     * Structured result of resolving a requested {@link BoneSemantic} under a {@link MissingBonePolicy}.
     *
     * @param requested        semantic role originally requested
     * @param resolvedSemantic semantic role that matched, or {@code null} when unresolved
     * @param targetBone       actual bone name in the skeleton, or {@code null} when unresolved
     * @param appliedPolicy    policy applied when {@code directMatch} is {@code false}, or {@code null} on direct match
     * @param directMatch      {@code true} when {@code requested} was directly bound in the skeleton
     * @param mirrored         {@code true} when the resolution crossed the YZ plane (e.g. {@link MissingBonePolicy#MIRRORED_COUNTERPART})
     * @param keepBindPose     {@code true} when {@link MissingBonePolicy#KEEP_BIND_IF_WEIGHTED} matched a weighted ancestor
     * @param originLine       human-readable diagnostic line recording the resolution path
     */
    public record Resolution(
            BoneSemantic requested,
            BoneSemantic resolvedSemantic,
            String targetBone,
            MissingBonePolicy appliedPolicy,
            boolean directMatch,
            boolean mirrored,
            boolean keepBindPose,
            String originLine) {
        public Resolution {
            Objects.requireNonNull(requested, "requested");
            Objects.requireNonNull(originLine, "originLine");
        }

        /**
         * Returns {@code true} when retargeting should emit animation tracks to {@link #targetBone()}.
         * Returns {@code false} when skipped, unresolved, or preserved in bind pose ({@link #keepBindPose()}).
         */
        public boolean isResolved() {
            return targetBone != null && !keepBindPose;
        }
    }

    private final Map<BoneSemantic, String> targets;
    private final Map<String, Float> boneSides;
    private final Map<String, String> parentByBone;
    private final List<String> boneNames;
    private final BoneWeightProbe weightProbe;

    private SkeletonBinding(
            Map<BoneSemantic, String> targets,
            Map<String, Float> boneSides,
            Map<String, String> parentByBone,
            List<String> boneNames,
            BoneWeightProbe weightProbe) {
        if (targets.isEmpty()) {
            this.targets = Map.of();
        } else {
            this.targets = Collections.unmodifiableMap(new EnumMap<>(targets));
        }
        this.boneSides = Collections.unmodifiableMap(new LinkedHashMap<>(boneSides));
        this.parentByBone = Collections.unmodifiableMap(new LinkedHashMap<>(parentByBone));
        this.boneNames = List.copyOf(boneNames);
        this.weightProbe = weightProbe != null ? weightProbe : BoneWeightProbe.NONE;
    }

    /**
     * Resolves a {@link SkeletonBinding} from lightweight bone descriptors with no weight probe.
     *
     * @param bones skeleton bone nodes
     * @return immutable {@link SkeletonBinding}
     */
    public static SkeletonBinding resolve(List<BoneNode> bones) {
        return resolve(bones, null);
    }

    /**
     * Resolves a {@link SkeletonBinding} from lightweight bone descriptors and an optional weight probe.
     *
     * @param bones   skeleton bone nodes
     * @param weights optional skin weight probe (may be {@code null})
     * @return immutable {@link SkeletonBinding}
     */
    public static SkeletonBinding resolve(List<BoneNode> bones, BoneWeightProbe weights) {
        Objects.requireNonNull(bones, "bones");
        if (bones.isEmpty()) {
            return weights == null ? EMPTY : new SkeletonBinding(Map.of(), Map.of(), Map.of(), List.of(), weights);
        }
        LinkedHashMap<String, String> normalizedToActual = new LinkedHashMap<>();
        LinkedHashMap<String, Float> sideByActual = new LinkedHashMap<>();
        LinkedHashMap<String, String> parentMap = new LinkedHashMap<>();
        List<String> names = new ArrayList<>(bones.size());

        for (BoneNode bone : bones) {
            Objects.requireNonNull(bone, "bone");
            String actual = bone.name();
            names.add(actual);
            if (bone.parentName() != null) {
                parentMap.putIfAbsent(actual, bone.parentName());
            }
            String normalized = BoneAliasTable.normalize(actual);
            if (!normalized.isEmpty()) {
                normalizedToActual.putIfAbsent(normalized, actual);
                float side = bone.pivotX() == 0.0f ? 0.0f : Math.signum(bone.pivotX());
                sideByActual.putIfAbsent(actual, side);
            }
        }

        EnumMap<BoneSemantic, String> resolvedTargets = new EnumMap<>(BoneSemantic.class);
        for (BoneSemantic semantic : BoneSemantic.values()) {
            for (String alias : BoneAliasTable.aliasesFor(semantic)) {
                String actual = normalizedToActual.get(alias);
                if (actual != null) {
                    resolvedTargets.put(semantic, actual);
                    break;
                }
            }
        }
        return new SkeletonBinding(resolvedTargets, sideByActual, parentMap, names, weights);
    }

    /**
     * Resolves a {@link SkeletonBinding} directly from a core {@link Skeleton} with no weight probe.
     *
     * @param skeleton immutable core skeleton
     * @return immutable {@link SkeletonBinding}
     */
    public static SkeletonBinding resolve(Skeleton skeleton) {
        return resolve(skeleton, null);
    }

    /**
     * Resolves a {@link SkeletonBinding} directly from a core {@link Skeleton} and an optional weight probe.
     *
     * @param skeleton immutable core skeleton
     * @param weights  optional skin weight probe (may be {@code null})
     * @return immutable {@link SkeletonBinding}
     */
    public static SkeletonBinding resolve(Skeleton skeleton, BoneWeightProbe weights) {
        Objects.requireNonNull(skeleton, "skeleton");
        int count = skeleton.boneCount();
        List<String> names = skeleton.names();
        List<BoneNode> nodes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int parentIndex = skeleton.parent(i);
            String parentName = parentIndex >= 0 ? names.get(parentIndex) : null;
            nodes.add(new BoneNode(names.get(i), parentName, skeleton.pivot(i, 0)));
        }
        return resolve(nodes, weights);
    }

    /** Immutable map from bound {@link BoneSemantic} roles to actual bone names. */
    public Map<BoneSemantic, String> targets() {
        return targets;
    }

    /** Immutable map from actual bone name to geometric side ({@code +1.0f}, {@code -1.0f}, or {@code 0.0f}). */
    public Map<String, Float> boneSides() {
        return boneSides;
    }

    /** Immutable map from actual bone name to parent bone name (only entries with known parents). */
    public Map<String, String> parentByBone() {
        return parentByBone;
    }

    /** Immutable list of all bone names in skeleton order. */
    public List<String> boneNames() {
        return boneNames;
    }

    /** Returns the directly bound actual bone name for {@code semantic}, or {@code null} if absent. */
    public String targetOf(BoneSemantic semantic) {
        Objects.requireNonNull(semantic, "semantic");
        return targets.get(semantic);
    }

    /** Returns {@code true} if {@code semantic} is directly bound in this skeleton. */
    public boolean hasSemantic(BoneSemantic semantic) {
        return targetOf(semantic) != null;
    }

    /** Returns {@code true} if no semantic roles were resolved. */
    public boolean isEmpty() {
        return targets.isEmpty();
    }

    /**
     * Returns the geometric side of {@code actualBone}: {@code +1.0f} for +X, {@code -1.0f} for -X,
     * or {@code 0.0f} for midline or unknown bones.
     *
     * @param actualBone actual bone name in this skeleton (may be {@code null})
     * @return {@code +1.0f}, {@code -1.0f}, or {@code 0.0f}
     */
    public float sideOf(String actualBone) {
        if (actualBone == null || boneSides.isEmpty()) {
            return 0.0f;
        }
        Float side = boneSides.get(actualBone);
        return side == null ? 0.0f : side;
    }

    /**
     * Determines whether remapping {@code presetBoneName} (authored in vanilla humanoid coordinates)
     * onto {@code targetBoneName} requires YZ-plane mirroring.
     *
     * <p>Returns {@code true} only when both sides are known (non-zero) and opposite in sign.</p>
     *
     * @param presetBoneName source preset bone name
     * @param targetBoneName target actual bone name in this skeleton
     * @return {@code true} if mirroring is required
     */
    public boolean mirrorsPresetBone(String presetBoneName, String targetBoneName) {
        float presetSide = BoneAliasTable.presetSideOf(presetBoneName);
        if (presetSide == 0.0f) {
            return false;
        }
        float targetSide = sideOf(targetBoneName);
        return targetSide != 0.0f && presetSide * targetSide < 0.0f;
    }

    /**
     * Determines whether mapping a {@link BoneSemantic} onto {@code targetBoneName} crosses the YZ plane.
     *
     * @param semantic       source semantic role
     * @param targetBoneName target actual bone name
     * @return {@code true} if mirroring is required
     */
    public boolean mirrorsSemantic(BoneSemantic semantic, String targetBoneName) {
        Objects.requireNonNull(semantic, "semantic");
        float presetSide = semantic.presetSide();
        if (presetSide == 0.0f) {
            return false;
        }
        float targetSide = sideOf(targetBoneName);
        return targetSide != 0.0f && presetSide * targetSide < 0.0f;
    }

    /**
     * Resolves {@code requested} using direct binding first, then {@code policy} when missing.
     *
     * @param requested semantic role to resolve
     * @param policy    fallback policy when {@code requested} is absent
     * @return structured {@link Resolution} with target bone, flags, and diagnostic {@code originLine}
     */
    public Resolution resolveTarget(BoneSemantic requested, MissingBonePolicy policy) {
        Objects.requireNonNull(requested, "requested");
        Objects.requireNonNull(policy, "policy");
        String direct = targets.get(requested);
        if (direct != null) {
            return new Resolution(
                    requested,
                    requested,
                    direct,
                    null,
                    true,
                    false,
                    false,
                    "DIRECT: " + requested + " => " + direct);
        }
        return switch (policy) {
            case SKIP -> new Resolution(
                    requested,
                    null,
                    null,
                    MissingBonePolicy.SKIP,
                    false,
                    false,
                    false,
                    "SKIP: " + requested + " missing");
            case FALLBACK_ANCESTOR -> resolveAncestor(requested);
            case FALLBACK_CHILD -> resolveChild(requested);
            case MIRRORED_COUNTERPART -> resolveMirroredCounterpart(requested);
            case KEEP_BIND_IF_WEIGHTED -> resolveKeepBindIfWeighted(requested);
        };
    }

    /**
     * Resolves a hand locator or held-item anchor along its bounded limb fallback chain
     * (e.g. {@code RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM}),
     * stopping at the upper arm so locators do not jump onto torso bones.
     *
     * @param locatorSemantic locator or item semantic role
     * @return structured {@link Resolution} with diagnostic {@code originLine}
     */
    public Resolution resolveLocator(BoneSemantic locatorSemantic) {
        Objects.requireNonNull(locatorSemantic, "locatorSemantic");
        List<BoneSemantic> chain = switch (locatorSemantic) {
            case RIGHT_HAND_LOCATOR -> RIGHT_LOCATOR_CHAIN;
            case LEFT_HAND_LOCATOR -> LEFT_LOCATOR_CHAIN;
            case RIGHT_ITEM -> RIGHT_ITEM_CHAIN;
            case LEFT_ITEM -> LEFT_ITEM_CHAIN;
            default -> null;
        };
        if (chain == null) {
            return resolveTarget(locatorSemantic, MissingBonePolicy.FALLBACK_ANCESTOR);
        }
        String direct = targets.get(locatorSemantic);
        if (direct != null) {
            return new Resolution(
                    locatorSemantic,
                    locatorSemantic,
                    direct,
                    null,
                    true,
                    false,
                    false,
                    "DIRECT: " + locatorSemantic + " => " + direct);
        }
        StringBuilder path = new StringBuilder(locatorSemantic.name());
        for (int i = 1; i < chain.size(); i++) {
            BoneSemantic candidate = chain.get(i);
            path.append(" -> ").append(candidate.name());
            String actual = targets.get(candidate);
            if (actual != null) {
                return new Resolution(
                        locatorSemantic,
                        candidate,
                        actual,
                        MissingBonePolicy.FALLBACK_ANCESTOR,
                        false,
                        false,
                        false,
                        "LOCATOR_FALLBACK: " + path + " => " + actual);
            }
        }
        return new Resolution(
                locatorSemantic,
                null,
                null,
                MissingBonePolicy.FALLBACK_ANCESTOR,
                false,
                false,
                false,
                "LOCATOR_FALLBACK: " + path + " => none");
    }

    private Resolution resolveAncestor(BoneSemantic requested) {
        StringBuilder path = new StringBuilder(requested.name());
        BoneSemantic cur = requested.parentFallback();
        while (cur != null) {
            path.append(" -> ").append(cur.name());
            String actual = targets.get(cur);
            if (actual != null) {
                return new Resolution(
                        requested,
                        cur,
                        actual,
                        MissingBonePolicy.FALLBACK_ANCESTOR,
                        false,
                        false,
                        false,
                        "FALLBACK_ANCESTOR: " + path + " => " + actual);
            }
            cur = cur.parentFallback();
        }
        return new Resolution(
                requested,
                null,
                null,
                MissingBonePolicy.FALLBACK_ANCESTOR,
                false,
                false,
                false,
                "FALLBACK_ANCESTOR: " + path + " => none");
    }

    private Resolution resolveChild(BoneSemantic requested) {
        StringBuilder path = new StringBuilder(requested.name());
        BoneSemantic cur = requested.childFallback();
        while (cur != null) {
            path.append(" -> ").append(cur.name());
            String actual = targets.get(cur);
            if (actual != null) {
                return new Resolution(
                        requested,
                        cur,
                        actual,
                        MissingBonePolicy.FALLBACK_CHILD,
                        false,
                        false,
                        false,
                        "FALLBACK_CHILD: " + path + " => " + actual);
            }
            cur = cur.childFallback();
        }
        return new Resolution(
                requested,
                null,
                null,
                MissingBonePolicy.FALLBACK_CHILD,
                false,
                false,
                false,
                "FALLBACK_CHILD: " + path + " => none");
    }

    private Resolution resolveMirroredCounterpart(BoneSemantic requested) {
        BoneSemantic counterpart = requested.mirroredCounterpart();
        if (counterpart == null) {
            return new Resolution(
                    requested,
                    null,
                    null,
                    MissingBonePolicy.MIRRORED_COUNTERPART,
                    false,
                    false,
                    false,
                    "MIRRORED_COUNTERPART: " + requested + " has no counterpart");
        }
        String actual = targets.get(counterpart);
        if (actual != null) {
            return new Resolution(
                    requested,
                    counterpart,
                    actual,
                    MissingBonePolicy.MIRRORED_COUNTERPART,
                    false,
                    true,
                    false,
                    "MIRRORED_COUNTERPART: " + requested + " -> " + counterpart + " => " + actual);
        }
        return new Resolution(
                requested,
                null,
                null,
                MissingBonePolicy.MIRRORED_COUNTERPART,
                false,
                false,
                false,
                "MIRRORED_COUNTERPART: " + requested + " -> " + counterpart + " => none");
    }

    private Resolution resolveKeepBindIfWeighted(BoneSemantic requested) {
        StringBuilder path = new StringBuilder(requested.name());
        BoneSemantic cur = requested.parentFallback();
        while (cur != null) {
            path.append(" -> ").append(cur.name());
            String candidate = targets.get(cur);
            if (candidate != null && weightProbe.isWeighted(candidate)) {
                return new Resolution(
                        requested,
                        cur,
                        candidate,
                        MissingBonePolicy.KEEP_BIND_IF_WEIGHTED,
                        false,
                        false,
                        true,
                        "KEEP_BIND_IF_WEIGHTED: " + path + " => bind-pose on weighted " + candidate);
            }
            cur = cur.parentFallback();
        }
        return new Resolution(
                requested,
                null,
                null,
                MissingBonePolicy.KEEP_BIND_IF_WEIGHTED,
                false,
                false,
                false,
                "KEEP_BIND_IF_WEIGHTED: " + requested + " => skipped (unweighted)");
    }
}
