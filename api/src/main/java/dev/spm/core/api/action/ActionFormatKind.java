package dev.spm.core.api.action;

import dev.spm.core.api.FormatHint;
import dev.spm.core.api.ModelSourceKind;
import java.util.Optional;

/**
 * Binder family used by {@code supports} / {@code requiredFor} capability declarations.
 *
 * <p>Capabilities are declared per binder family rather than per {@link ModelSourceKind}
 * packaging variant: a YSM manifest, a legacy YSM archive and a compiled YSM payload all bind
 * actions the same way. Use {@link #of(ModelSourceKind)} or {@link #of(FormatHint)} to map an
 * import to its family.
 */
public enum ActionFormatKind {
    /** YesSteveModel packs: model-supplied clips bound by convention, regex and explicit tables. */
    YSM,
    /** Blockbench projects/packs and Bedrock geometry: usually no clips, everything falls back. */
    BBMODEL,
    /** Figura avatars: Lua may trigger existing IDs but never takes part in clip resolution. */
    FIGURA;

    /**
     * Maps an import source kind to its binder family.
     *
     * @param kind the source kind
     * @return the family, or empty for kinds without an action binder (glTF, V3D, unknown)
     */
    public static Optional<ActionFormatKind> of(ModelSourceKind kind) {
        if (kind == null) {
            return Optional.empty();
        }
        return switch (kind) {
            case YSM_MANIFEST, YSM_LEGACY_ARCHIVE, YSM_COMPILED_WIRE, YSM_V3_CONTAINER -> Optional.of(YSM);
            case BBMODEL_PROJECT, BBMODEL_PACK, BEDROCK_PACK -> Optional.of(BBMODEL);
            case FIGURA_AVATAR, FIGURA_NBT -> Optional.of(FIGURA);
            case GLTF_GLB, V3D_PACKAGE, UNKNOWN -> Optional.empty();
        };
    }

    /**
     * Maps an import format hint to its binder family.
     *
     * @param hint the hint
     * @return the family, or empty for hints without an action binder ({@code AUTO}, V3D, glTF)
     */
    public static Optional<ActionFormatKind> of(FormatHint hint) {
        if (hint == null) {
            return Optional.empty();
        }
        return switch (hint) {
            case YSM, YSM_PAYLOAD, YSM_V3 -> Optional.of(YSM);
            case BEDROCK, BBMODEL -> Optional.of(BBMODEL);
            case FIGURA -> Optional.of(FIGURA);
            case AUTO, V3D, GLTF, GLB -> Optional.empty();
        };
    }
}
