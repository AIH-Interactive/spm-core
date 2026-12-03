package dev.spm.core.scene.procedural;

import dev.spm.core.api.skeleton.BoneSemantic;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable result of {@link ProceduralHumanoidPoseSolver}: local Euler-angle deltas keyed by
 * {@link BoneSemantic}, plus the host pose name and an optional root translation.
 *
 * <p>Angles are in radians in host storage space (the space {@code ModelScenePose} consumes):
 * {@code Rz·Ry·Rx} composition, {@code +X} arm pitch = forward raise. All 14
 * {@link #POSE_SEMANTICS} are always present; bones the host never writes are zero.</p>
 *
 * <p>Arrays are defensive copies in both directions, so instances are true immutable snapshots.</p>
 */
public final class ProceduralPoseOutput {

    /** Semantic roles this solver fills. */
    public static final Set<BoneSemantic> POSE_SEMANTICS = Collections.unmodifiableSet(EnumSet.of(
            BoneSemantic.HEAD,
            BoneSemantic.BODY,
            BoneSemantic.LEFT_UPPER_ARM,
            BoneSemantic.RIGHT_UPPER_ARM,
            BoneSemantic.LEFT_FOREARM,
            BoneSemantic.RIGHT_FOREARM,
            BoneSemantic.LEFT_HAND,
            BoneSemantic.RIGHT_HAND,
            BoneSemantic.LEFT_UPPER_LEG,
            BoneSemantic.RIGHT_UPPER_LEG,
            BoneSemantic.LEFT_LOWER_LEG,
            BoneSemantic.RIGHT_LOWER_LEG,
            BoneSemantic.LEFT_FOOT,
            BoneSemantic.RIGHT_FOOT));

    private final Map<BoneSemantic, float[]> eulers;
    private final String poseName;
    private final SpearState spearState;
    private final float[] rootTranslation;

    ProceduralPoseOutput(Map<BoneSemantic, float[]> eulers, String poseName,
                        SpearState spearState, float[] rootTranslation) {
        Objects.requireNonNull(eulers, "eulers");
        Objects.requireNonNull(poseName, "poseName");
        Objects.requireNonNull(spearState, "spearState");
        Objects.requireNonNull(rootTranslation, "rootTranslation");
        EnumMap<BoneSemantic, float[]> copy = new EnumMap<>(BoneSemantic.class);
        for (BoneSemantic semantic : POSE_SEMANTICS) {
            float[] value = eulers.get(semantic);
            copy.put(semantic, value == null ? new float[3] : value.clone());
        }
        this.eulers = Collections.unmodifiableMap(copy);
        this.poseName = poseName;
        this.spearState = spearState;
        this.rootTranslation = rootTranslation.clone();
    }

    /**
     * Returns the local Euler delta {@code [x, y, z]} in radians for {@code semantic}.
     *
     * @param semantic requested role
     * @return a fresh 3-element array; zeros when the role is outside {@link #POSE_SEMANTICS}
     */
    public float[] eulerFor(BoneSemantic semantic) {
        Objects.requireNonNull(semantic, "semantic");
        float[] value = eulers.get(semantic);
        return value == null ? new float[3] : value.clone();
    }

    /** Returns {@code true} when this output carries a value for {@code semantic}. */
    public boolean has(BoneSemantic semantic) {
        return eulers.containsKey(semantic);
    }

    /** Immutable snapshot of all semantic Euler deltas (values are copies). */
    public Map<BoneSemantic, float[]> eulers() {
        EnumMap<BoneSemantic, float[]> copy = new EnumMap<>(BoneSemantic.class);
        eulers.forEach((semantic, value) -> copy.put(semantic, value.clone()));
        return Collections.unmodifiableMap(copy);
    }

    /** Host pose name ({@code idle}, {@code walk}, {@code run}, {@code use_bow}, ...). */
    public String poseName() {
        return poseName;
    }

    /** Resolved spear state (derived from the branch actually applied). */
    public SpearState spearState() {
        return spearState;
    }

    /** Optional root translation {@code [x, y, z]}; zeros unless the caller supplied one. */
    public float[] rootTranslation() {
        return rootTranslation.clone();
    }
}
