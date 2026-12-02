package dev.spm.core.api.action;

import java.util.Map;

/**
 * Format binder for Figura avatars ({@link ActionFormatKind#FIGURA}).
 *
 * <p><strong>Iron law (§2.4):</strong> Figura does <em>not</em> participate in
 * {@code ActionId -> clip} resolution. Lua scripts may trigger existing {@link ActionId}s or
 * apply end-of-pipeline pose overrides, but may never inject or select arbitrary clip names.
 * Consequently this binder always returns an empty {@link ActionBindingTable}, causing every
 * action to resolve through the engine library and vanilla humanoid fallback tiers just like
 * {@link BbmodelBinder}.
 */
public final class FiguraBinder implements FormatBinder {
    /** Singleton instance. */
    public static final FiguraBinder INSTANCE = new FiguraBinder();

    private FiguraBinder() {
    }

    @Override
    public ActionFormatKind format() {
        return ActionFormatKind.FIGURA;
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
        return ActionBindingTable.empty();
    }
}
