package dev.spm.core.format.bbmodel;

import dev.spm.core.api.ImportDiagnostic;
import java.util.Objects;

/**
 * One non-fatal degradation raised while importing a Blockbench project.
 *
 * <p>Real community projects are authored by many Blockbench versions and by exporters that leave
 * optional metadata out, so the importer keeps going instead of failing the whole package. Every such
 * decision is reported here so a Host can distinguish "imported exactly as authored" from "imported
 * through a documented downgrade path". {@link #code()} is stable and machine readable;
 * {@link #message()} is human readable and is not part of the contract.
 *
 * <p>The constants below are the codes this module emits. A caller that only cares whether a
 * downgrade happened can test {@code code().equals(BbmodelDiagnostic.VERSION_DOWNGRADE)} or match on
 * the {@code *-degraded}/{@code *-ignored}/{@code *-attached} families.
 */
public record BbmodelDiagnostic(ImportDiagnostic.Severity severity, String code, String message) {
    /** A project version outside the natively implemented semantics; the nearest rule set was used. */
    public static final String VERSION_DOWNGRADE = "version-downgrade";
    /** A field was present but unreadable, and the documented default was substituted. */
    public static final String FIELD_DEFAULTED = "field-defaulted";
    /** A field was present in a shape this importer normalizes rather than rejects. */
    public static final String FIELD_NORMALIZED = "field-normalized";
    /** An element type has no geometry here; it is retained as a transform-only bone. */
    public static final String ELEMENT_DEGRADED = "element-degraded";
    /** An element that the outliner never placed was attached to the root bone. */
    public static final String ORPHAN_ATTACHED = "orphan-attached";
    /** A group that the outliner never placed was dropped, while its elements were attached. */
    public static final String GROUP_UNPLACED = "group-unplaced";
    /** A cube carried {@code rescale}; the flag is archival metadata here and does not change geometry. */
    public static final String CUBE_RESCALE_IGNORED = "cube-rescale-ignored";
    /** A UV quarter turn was not usable and the face keeps its unturned mapping. */
    public static final String UV_ROTATION_IGNORED = "uv-rotation-ignored";
    /** A face texture reference could not be resolved and the default material is used. */
    public static final String TEXTURE_REFERENCE_DEGRADED = "texture-reference-degraded";

    public BbmodelDiagnostic {
        Objects.requireNonNull(severity, "severity");
        if (Objects.requireNonNull(code, "code").isBlank()) {
            throw new IllegalArgumentException("Blank BBModel diagnostic code");
        }
        if (Objects.requireNonNull(message, "message").isBlank() || message.length() > 2048) {
            throw new IllegalArgumentException("Invalid BBModel diagnostic message");
        }
    }
}
