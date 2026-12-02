package dev.spm.core.api.action;

import java.util.Map;

/**
 * Format binder for Blockbench / Bedrock geometry models ({@link ActionFormatKind#BBMODEL}).
 *
 * <p>Blockbench models normally ship zero action clips and rely on the catalog's fallback chains
 * and the engine library (falling back to vanilla humanoid procedural poses when absent). Only
 * explicit bindings declared by the pack are registered here; no convention guessing or regex
 * matching is performed.
 */
public final class BbmodelBinder implements FormatBinder {
    /** Singleton instance. */
    public static final BbmodelBinder INSTANCE = new BbmodelBinder();

    private BbmodelBinder() {
    }

    @Override
    public ActionFormatKind format() {
        return ActionFormatKind.BBMODEL;
    }

    @Override
    public ActionBindingTable bind(
            ActionCatalog catalog,
            ModelClipInventory inventory,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson) {
        if (catalog == null) {
            throw new IllegalArgumentException("catalog must not be null");
        }
        ModelClipInventory clips = inventory == null ? ModelClipInventory.empty() : inventory;
        return ActionBindingTable.builder()
                .thirdPersonClips(clips.thirdPersonClips())
                .firstPersonClips(clips.firstPersonClips())
                .explicitAll(ActionPerspective.THIRD_PERSON, explicitThirdPerson)
                .explicitAll(ActionPerspective.FIRST_PERSON, explicitFirstPerson)
                .build();
    }
}
