package dev.spm.core.api.skeleton;

/**
 * Stable semantic bone roles shared across animation action descriptors, skeleton binding,
 * and cross-format retargeting.
 *
 * <p>{@link #LEFT_ITEM} / {@link #RIGHT_ITEM} (held-item attachment nodes) are intentionally
 * distinct from {@link #LEFT_HAND_LOCATOR} / {@link #RIGHT_HAND_LOCATOR} (locator anchors)
 * and from physical limb bones ({@link #LEFT_HAND}, {@link #RIGHT_HAND}, etc.).</p>
 */
public enum BoneSemantic {
    HEAD,
    BODY,
    HIPS,
    LEFT_UPPER_ARM,
    RIGHT_UPPER_ARM,
    LEFT_FOREARM,
    RIGHT_FOREARM,
    LEFT_HAND,
    RIGHT_HAND,
    LEFT_UPPER_LEG,
    RIGHT_UPPER_LEG,
    LEFT_LOWER_LEG,
    RIGHT_LOWER_LEG,
    LEFT_FOOT,
    RIGHT_FOOT,
    LEFT_HAND_LOCATOR,
    RIGHT_HAND_LOCATOR,
    LEFT_ITEM,
    RIGHT_ITEM,
    ROOT,
    WAIST,
    NECK;

    /** Vanilla humanoid reference side: {@code +1.0f} for left (+X), {@code -1.0f} for right (-X), {@code 0.0f} for midline. */
    public float presetSide() {
        return switch (this) {
            case LEFT_UPPER_ARM, LEFT_FOREARM, LEFT_HAND, LEFT_HAND_LOCATOR, LEFT_ITEM,
                    LEFT_UPPER_LEG, LEFT_LOWER_LEG, LEFT_FOOT -> 1.0f;
            case RIGHT_UPPER_ARM, RIGHT_FOREARM, RIGHT_HAND, RIGHT_HAND_LOCATOR, RIGHT_ITEM,
                    RIGHT_UPPER_LEG, RIGHT_LOWER_LEG, RIGHT_FOOT -> -1.0f;
            case HEAD, BODY, HIPS, ROOT, WAIST, NECK -> 0.0f;
        };
    }

    public boolean isLeft() {
        return presetSide() > 0.0f;
    }

    public boolean isRight() {
        return presetSide() < 0.0f;
    }

    public boolean isMidline() {
        return presetSide() == 0.0f;
    }

    public boolean isLocator() {
        return this == LEFT_HAND_LOCATOR || this == RIGHT_HAND_LOCATOR;
    }

    public boolean isItem() {
        return this == LEFT_ITEM || this == RIGHT_ITEM;
    }

    /**
     * Immediate anatomical parent semantic for ancestor fallback, or {@code null} for {@link #ROOT}.
     *
     * <p>Walk repeatedly to traverse the full chain (e.g.
     * {@code RIGHT_ITEM -> RIGHT_HAND_LOCATOR -> RIGHT_HAND -> RIGHT_FOREARM -> RIGHT_UPPER_ARM -> BODY -> WAIST -> HIPS -> ROOT}).</p>
     */
    public BoneSemantic parentFallback() {
        return switch (this) {
            case ROOT -> null;
            case HIPS -> ROOT;
            case WAIST -> HIPS;
            case BODY -> WAIST;
            case NECK -> BODY;
            case HEAD -> NECK;
            case LEFT_UPPER_ARM, RIGHT_UPPER_ARM -> BODY;
            case LEFT_FOREARM -> LEFT_UPPER_ARM;
            case RIGHT_FOREARM -> RIGHT_UPPER_ARM;
            case LEFT_HAND -> LEFT_FOREARM;
            case RIGHT_HAND -> RIGHT_FOREARM;
            case LEFT_HAND_LOCATOR -> LEFT_HAND;
            case RIGHT_HAND_LOCATOR -> RIGHT_HAND;
            case LEFT_ITEM -> LEFT_HAND_LOCATOR;
            case RIGHT_ITEM -> RIGHT_HAND_LOCATOR;
            case LEFT_UPPER_LEG, RIGHT_UPPER_LEG -> HIPS;
            case LEFT_LOWER_LEG -> LEFT_UPPER_LEG;
            case RIGHT_LOWER_LEG -> RIGHT_UPPER_LEG;
            case LEFT_FOOT -> LEFT_LOWER_LEG;
            case RIGHT_FOOT -> RIGHT_LOWER_LEG;
        };
    }

    /**
     * Immediate anatomical child semantic for child fallback, or {@code null} for leaf roles.
     */
    public BoneSemantic childFallback() {
        return switch (this) {
            case ROOT -> HIPS;
            case HIPS -> WAIST;
            case WAIST -> BODY;
            case BODY -> NECK;
            case NECK -> HEAD;
            case LEFT_UPPER_ARM -> LEFT_FOREARM;
            case RIGHT_UPPER_ARM -> RIGHT_FOREARM;
            case LEFT_FOREARM -> LEFT_HAND;
            case RIGHT_FOREARM -> RIGHT_HAND;
            case LEFT_HAND -> LEFT_HAND_LOCATOR;
            case RIGHT_HAND -> RIGHT_HAND_LOCATOR;
            case LEFT_HAND_LOCATOR -> LEFT_ITEM;
            case RIGHT_HAND_LOCATOR -> RIGHT_ITEM;
            case LEFT_UPPER_LEG -> LEFT_LOWER_LEG;
            case RIGHT_UPPER_LEG -> RIGHT_LOWER_LEG;
            case LEFT_LOWER_LEG -> LEFT_FOOT;
            case RIGHT_LOWER_LEG -> RIGHT_FOOT;
            case HEAD, LEFT_ITEM, RIGHT_ITEM, LEFT_FOOT, RIGHT_FOOT -> null;
        };
    }

    /**
     * Opposite-side semantic role across the YZ plane, or {@code null} for midline bones.
     */
    public BoneSemantic mirroredCounterpart() {
        return switch (this) {
            case LEFT_UPPER_ARM -> RIGHT_UPPER_ARM;
            case RIGHT_UPPER_ARM -> LEFT_UPPER_ARM;
            case LEFT_FOREARM -> RIGHT_FOREARM;
            case RIGHT_FOREARM -> LEFT_FOREARM;
            case LEFT_HAND -> RIGHT_HAND;
            case RIGHT_HAND -> LEFT_HAND;
            case LEFT_UPPER_LEG -> RIGHT_UPPER_LEG;
            case RIGHT_UPPER_LEG -> LEFT_UPPER_LEG;
            case LEFT_LOWER_LEG -> RIGHT_LOWER_LEG;
            case RIGHT_LOWER_LEG -> LEFT_LOWER_LEG;
            case LEFT_FOOT -> RIGHT_FOOT;
            case RIGHT_FOOT -> LEFT_FOOT;
            case LEFT_HAND_LOCATOR -> RIGHT_HAND_LOCATOR;
            case RIGHT_HAND_LOCATOR -> LEFT_HAND_LOCATOR;
            case LEFT_ITEM -> RIGHT_ITEM;
            case RIGHT_ITEM -> LEFT_ITEM;
            case HEAD, BODY, HIPS, ROOT, WAIST, NECK -> null;
        };
    }
}
