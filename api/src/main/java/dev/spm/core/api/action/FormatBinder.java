package dev.spm.core.api.action;

import java.util.Map;

/**
 * Format-specific adapter that builds an {@link ActionBindingTable} from a model's clips and
 * explicit bindings.
 *
 * <p><strong>Iron law (§2.4):</strong> format differences exist <em>only</em> in implementations of
 * this interface and in catalog capability declarations ({@code supports} / {@code requiredFor}).
 * The action vocabulary, state machine and resolver never branch on format.
 */
public sealed interface FormatBinder permits YsmBinder, BbmodelBinder, FiguraBinder {
    /**
     * Returns the format family this binder handles.
     *
     * @return the format family
     */
    ActionFormatKind format();

    /**
     * Produces a model's immutable {@link ActionBindingTable}.
     *
     * @param catalog the action catalog
     * @param inventory the model's third-person and first-person clip names
     * @param explicitThirdPerson optional explicit bindings for third-person (may be empty)
     * @param explicitFirstPerson optional explicit bindings for first-person (may be empty)
     * @return the binding table
     */
    ActionBindingTable bind(
            ActionCatalog catalog,
            ModelClipInventory inventory,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson);

    /**
     * Convenience overload with no explicit bindings.
     *
     * @param catalog the action catalog
     * @param inventory the model's clip inventory
     * @return the binding table
     */
    default ActionBindingTable bind(ActionCatalog catalog, ModelClipInventory inventory) {
        return bind(catalog, inventory, Map.of(), Map.of());
    }

    /**
     * Returns the canonical binder for a format family.
     *
     * @param format the format family
     * @return the binder
     */
    static FormatBinder forFormat(ActionFormatKind format) {
        if (format == null) {
            throw new IllegalArgumentException("format must not be null");
        }
        return switch (format) {
            case YSM -> YsmBinder.INSTANCE;
            case BBMODEL -> BbmodelBinder.INSTANCE;
            case FIGURA -> FiguraBinder.INSTANCE;
        };
    }
}
