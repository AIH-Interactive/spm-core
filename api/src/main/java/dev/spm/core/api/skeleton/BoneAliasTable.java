package dev.spm.core.api.skeleton;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Single authoritative bone alias normalization and lookup table.
 *
 * <p>Unifies the four historical host alias tables (preset semantics, first-person weapon arm
 * targets, semantic skeleton builder, and imported vanilla pose controller) into one immutable
 * implementation.</p>
 */
public final class BoneAliasTable {

    private static final Map<BoneSemantic, List<String>> ALIASES_BY_SEMANTIC;
    private static final Map<String, BoneSemantic> SEMANTIC_BY_ALIAS;

    static {
        EnumMap<BoneSemantic, List<String>> bySemantic = new EnumMap<>(BoneSemantic.class);
        bySemantic.put(BoneSemantic.ROOT, List.of("root", "all", "modelroot"));
        bySemantic.put(BoneSemantic.HIPS, List.of("hips", "pelvis", "hip"));
        bySemantic.put(BoneSemantic.WAIST, List.of("waist"));
        bySemantic.put(BoneSemantic.BODY, List.of("body", "torso", "chest", "upperbody", "vanillabody"));
        bySemantic.put(BoneSemantic.NECK, List.of("neck"));
        bySemantic.put(BoneSemantic.HEAD, List.of("head", "allhead", "vanillahead"));
        bySemantic.put(BoneSemantic.LEFT_UPPER_ARM, List.of(
                "leftarm", "leftupperarm", "leftuparm", "leftshoulder", "leftbicep", "vanillaleftarm", "armleft"));
        bySemantic.put(BoneSemantic.RIGHT_UPPER_ARM, List.of(
                "rightarm", "rightupperarm", "rightuparm", "rightshoulder", "rightbicep", "vanillarightarm", "armright"));
        bySemantic.put(BoneSemantic.LEFT_FOREARM, List.of("leftforearm", "leftlowerarm", "leftelbow"));
        bySemantic.put(BoneSemantic.RIGHT_FOREARM, List.of("rightforearm", "rightlowerarm", "rightelbow"));
        bySemantic.put(BoneSemantic.LEFT_HAND, List.of("lefthand", "leftwrist", "leftpalm"));
        bySemantic.put(BoneSemantic.RIGHT_HAND, List.of("righthand", "rightwrist", "rightpalm"));
        bySemantic.put(BoneSemantic.LEFT_UPPER_LEG, List.of(
                "leftleg", "leftupperleg", "leftthigh", "vanillaleftleg", "legleft"));
        bySemantic.put(BoneSemantic.RIGHT_UPPER_LEG, List.of(
                "rightleg", "rightupperleg", "rightthigh", "vanillarightleg", "legright"));
        bySemantic.put(BoneSemantic.LEFT_LOWER_LEG, List.of("leftlowerleg", "leftshin", "leftcalf"));
        bySemantic.put(BoneSemantic.RIGHT_LOWER_LEG, List.of("rightlowerleg", "rightshin", "rightcalf"));
        bySemantic.put(BoneSemantic.LEFT_FOOT, List.of("leftfoot", "leftboot"));
        bySemantic.put(BoneSemantic.RIGHT_FOOT, List.of("rightfoot", "rightboot"));
        bySemantic.put(BoneSemantic.LEFT_HAND_LOCATOR, List.of("lefthandlocator"));
        bySemantic.put(BoneSemantic.RIGHT_HAND_LOCATOR, List.of("righthandlocator"));
        bySemantic.put(BoneSemantic.LEFT_ITEM, List.of("leftitem"));
        bySemantic.put(BoneSemantic.RIGHT_ITEM, List.of("rightitem"));

        LinkedHashMap<String, BoneSemantic> byAlias = new LinkedHashMap<>();
        for (Map.Entry<BoneSemantic, List<String>> entry : bySemantic.entrySet()) {
            BoneSemantic semantic = entry.getKey();
            for (String alias : entry.getValue()) {
                BoneSemantic prev = byAlias.put(alias, semantic);
                if (prev != null) {
                    throw new IllegalStateException("Duplicate bone alias '" + alias + "' for " + prev + " and " + semantic);
                }
            }
        }
        ALIASES_BY_SEMANTIC = Collections.unmodifiableMap(bySemantic);
        SEMANTIC_BY_ALIAS = Collections.unmodifiableMap(byAlias);
    }

    private BoneAliasTable() {
    }

    /**
     * Normalizes a bone name by lowercasing and keeping only Unicode letters and digits.
     *
     * <p>CamelCase ({@code rightItem}, {@code leftLeg}), underscores ({@code right_arm}),
     * hyphens, and spaces all fold to their canonical alphanumeric form. Null or empty input
     * returns {@code ""}.</p>
     *
     * @param name raw bone name (may be {@code null})
     * @return normalized lowercase alphanumeric key
     */
    public static String normalize(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = Character.toLowerCase(name.charAt(i));
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Resolves any raw or normalized bone name to its {@link BoneSemantic}, or {@code null} if unknown.
     *
     * @param boneName raw or normalized bone name (may be {@code null})
     * @return matched {@link BoneSemantic}, or {@code null}
     */
    public static BoneSemantic semanticOf(String boneName) {
        String normalized = normalize(boneName);
        if (normalized.isEmpty()) {
            return null;
        }
        return SEMANTIC_BY_ALIAS.get(normalized);
    }

    /**
     * Returns the immutable priority-ordered list of normalized aliases for the given semantic role.
     *
     * @param semantic non-null semantic bone role
     * @return unmodifiable alias list in resolution priority order
     */
    public static List<String> aliasesFor(BoneSemantic semantic) {
        Objects.requireNonNull(semantic, "semantic");
        return ALIASES_BY_SEMANTIC.getOrDefault(semantic, List.of());
    }

    /**
     * Returns the immutable map of all normalized aliases to their {@link BoneSemantic}.
     *
     * @return unmodifiable alias map
     */
    public static Map<String, BoneSemantic> allAliases() {
        return SEMANTIC_BY_ALIAS;
    }

    /**
     * Classifies a preset bone name in the vanilla humanoid reference frame:
     * {@code +1.0f} for left (+X), {@code -1.0f} for right (-X), {@code 0.0f} for midline or unknown.
     *
     * @param boneName raw or normalized bone name (may be {@code null})
     * @return {@code +1.0f}, {@code -1.0f}, or {@code 0.0f}
     */
    public static float presetSideOf(String boneName) {
        String normalized = normalize(boneName);
        if (normalized.isEmpty()) {
            return 0.0f;
        }
        if (normalized.startsWith("right")
                || normalized.startsWith("armright")
                || normalized.startsWith("legright")) {
            return -1.0f;
        }
        if (normalized.startsWith("left")
                || normalized.startsWith("armleft")
                || normalized.startsWith("legleft")) {
            return 1.0f;
        }
        BoneSemantic semantic = SEMANTIC_BY_ALIAS.get(normalized);
        return semantic != null ? semantic.presetSide() : 0.0f;
    }

    /**
     * Maps any arm/hand/item bone alias to its canonical first-person weapon-arm target bone name
     * ({@code LeftArm}, {@code LeftForeArm}, {@code LeftHand}, {@code LeftHandLocator},
     * {@code RightArm}, {@code RightForeArm}, {@code RightHand}, {@code RightHandLocator}),
     * or {@code null} if the bone is not part of a first-person arm hierarchy.
     *
     * @param boneName raw or normalized bone name (may be {@code null})
     * @return canonical first-person arm bone name, or {@code null}
     */
    public static String firstPersonArmTarget(String boneName) {
        BoneSemantic semantic = semanticOf(boneName);
        if (semantic == null) {
            return null;
        }
        return switch (semantic) {
            case LEFT_UPPER_ARM -> "LeftArm";
            case LEFT_FOREARM -> "LeftForeArm";
            case LEFT_HAND -> "LeftHand";
            case LEFT_HAND_LOCATOR, LEFT_ITEM -> "LeftHandLocator";
            case RIGHT_UPPER_ARM -> "RightArm";
            case RIGHT_FOREARM -> "RightForeArm";
            case RIGHT_HAND -> "RightHand";
            case RIGHT_HAND_LOCATOR, RIGHT_ITEM -> "RightHandLocator";
            default -> null;
        };
    }
}
