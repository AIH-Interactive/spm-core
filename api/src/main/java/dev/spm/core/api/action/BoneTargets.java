package dev.spm.core.api.action;

import dev.spm.core.api.skeleton.BoneSemantic;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The semantic bones an action drives.
 *
 * <p>Catalog documents may use group tokens besides individual {@link BoneSemantic} names:
 * {@value #ARMS_TOKEN} (both upper arms, forearms and hands), {@value #LEGS_TOKEN} (both upper
 * legs, lower legs and feet) and {@value #ALL_TOKEN} (every semantic bone).
 *
 * @param bones the immutable, non-empty set of driven bones
 */
public record BoneTargets(Set<BoneSemantic> bones) {
    /** Group token for both arms. */
    public static final String ARMS_TOKEN = "ARMS";
    /** Group token for both legs. */
    public static final String LEGS_TOKEN = "LEGS";
    /** Group token for every semantic bone. */
    public static final String ALL_TOKEN = "ALL";

    private static final Set<BoneSemantic> ARMS = Collections.unmodifiableSet(EnumSet.of(
            BoneSemantic.LEFT_UPPER_ARM, BoneSemantic.RIGHT_UPPER_ARM,
            BoneSemantic.LEFT_FOREARM, BoneSemantic.RIGHT_FOREARM,
            BoneSemantic.LEFT_HAND, BoneSemantic.RIGHT_HAND));
    private static final Set<BoneSemantic> LEGS = Collections.unmodifiableSet(EnumSet.of(
            BoneSemantic.LEFT_UPPER_LEG, BoneSemantic.RIGHT_UPPER_LEG,
            BoneSemantic.LEFT_LOWER_LEG, BoneSemantic.RIGHT_LOWER_LEG,
            BoneSemantic.LEFT_FOOT, BoneSemantic.RIGHT_FOOT));

    /**
     * Copies and validates the bone set.
     *
     * @param bones the driven bones; must be non-empty and contain no {@code null}
     */
    public BoneTargets {
        if (bones == null || bones.isEmpty()) {
            throw new IllegalArgumentException("bone targets must not be empty");
        }
        EnumSet<BoneSemantic> copy = EnumSet.noneOf(BoneSemantic.class);
        for (BoneSemantic bone : bones) {
            if (bone == null) {
                throw new IllegalArgumentException("bone targets contain null");
            }
            copy.add(bone);
        }
        bones = Collections.unmodifiableSet(copy);
    }

    /**
     * Creates targets from individual bones.
     *
     * @param bones the bones
     * @return the targets
     */
    public static BoneTargets of(Collection<BoneSemantic> bones) {
        return new BoneTargets(bones == null ? Set.of() : Set.copyOf(bones));
    }

    /**
     * Returns targets covering every semantic bone.
     *
     * @return all bones
     */
    public static BoneTargets all() {
        return new BoneTargets(EnumSet.allOf(BoneSemantic.class));
    }

    /**
     * Parses catalog tokens: {@link BoneSemantic} constant names or the group tokens
     * {@value #ARMS_TOKEN}, {@value #LEGS_TOKEN}, {@value #ALL_TOKEN}.
     *
     * @param tokens the tokens, in any order
     * @return the union of every token
     * @throws IllegalArgumentException on an unknown token, a duplicate token or an empty list
     */
    public static BoneTargets parse(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new IllegalArgumentException("bone token list must not be empty");
        }
        EnumSet<BoneSemantic> result = EnumSet.noneOf(BoneSemantic.class);
        Set<String> seen = new java.util.HashSet<>();
        for (String token : tokens) {
            if (token == null || !seen.add(token)) {
                throw new IllegalArgumentException("null or duplicate bone token '" + token + "'");
            }
            switch (token) {
                case ARMS_TOKEN -> result.addAll(ARMS);
                case LEGS_TOKEN -> result.addAll(LEGS);
                case ALL_TOKEN -> result.addAll(EnumSet.allOf(BoneSemantic.class));
                default -> result.add(parseBone(token));
            }
        }
        return new BoneTargets(result);
    }

    private static BoneSemantic parseBone(String token) {
        for (BoneSemantic bone : BoneSemantic.values()) {
            if (bone.name().equals(token)) {
                return bone;
            }
        }
        throw new IllegalArgumentException("unknown bone token '" + token + "'");
    }

    /**
     * Tests whether a bone is driven.
     *
     * @param bone the bone
     * @return {@code true} if driven
     */
    public boolean contains(BoneSemantic bone) {
        return bones.contains(bone);
    }

    /**
     * Tests whether every semantic bone is driven.
     *
     * @return {@code true} for full-body actions
     */
    public boolean isAll() {
        return bones.size() == BoneSemantic.values().length;
    }
}
