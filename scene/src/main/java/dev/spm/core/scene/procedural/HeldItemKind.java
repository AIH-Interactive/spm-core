package dev.spm.core.scene.procedural;

/**
 * Host-independent classification of the item held in one hand, used by
 * {@link ProceduralHumanoidPoseSolver} to select held-item pose math.
 *
 * <p>Mirrors the host {@code InnerClassify.getImportedItemType(...)} string taxonomy
 * (host {@code ImportedVanillaPoseController} lines 367-387 / 406-450) without depending on
 * {@code ItemStack}. The classifier itself stays in the host adapter; only the resulting
 * category crosses into the core.</p>
 */
public enum HeldItemKind {
    /** Empty hand. */
    NONE,
    BOW,
    CROSSBOW,
    SHIELD,
    SPEAR,
    TRIDENT,
    LANCE,
    SWORD,
    AXE,
    PICKAXE,
    SHOVEL,
    HOE,
    MACE,
    /** Any other item with no dedicated pose math. */
    OTHER;

    /**
     * Host {@code isToolOrWeapon(String)} (line 537-546): sword, axe, pickaxe, shovel, hoe,
     * trident, lance, mace.
     */
    public boolean isToolOrWeapon() {
        return switch (this) {
            case SWORD, AXE, PICKAXE, SHOVEL, HOE, TRIDENT, LANCE, MACE -> true;
            default -> false;
        };
    }

    /** {@code true} for {@link #NONE}. */
    public boolean isEmpty() {
        return this == NONE;
    }
}
