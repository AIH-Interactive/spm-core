package dev.spm.core.api;

/**
 * What a container or file looked like before it was imported.
 *
 * <p>This is packaging information, not a claim about rendering: a {@code BBMODEL_PACK} and a
 * {@code BBMODEL_PROJECT} import to the same geometry, but a Host shows them differently and picks
 * a different default texture policy for each. The values are stable identifiers, never display
 * text.
 */
public enum ModelSourceKind {
    /** A pack with {@code ysm.json} at its root: the modern YesSteveModel manifest. */
    YSM_MANIFEST,
    /** A pack with {@code main.json}/{@code arm.json} and no manifest: the legacy YSM layout. */
    YSM_LEGACY_ARCHIVE,
    /** A compiled YSM wire payload, identified by its envelope header rather than by a name. */
    YSM_COMPILED_WIRE,
    /** A Figura avatar ( {@code avatar.json} plus at least one project). */
    FIGURA_AVATAR,
    /** A Figura {@code avatar.nbt} root. */
    FIGURA_NBT,
    /** A single Blockbench project file, not a pack. */
    BBMODEL_PROJECT,
    /** A pack holding one or more Blockbench projects and their textures. */
    BBMODEL_PACK,
    /** A Bedrock geometry pack ({@code *.geo.json}, {@code geometry.json}, {@code *.animation.json}). */
    BEDROCK_PACK,
    /** A glTF 2.0 or GLB document. */
    GLTF_GLB,
    /** A verified V3D package root ({@code v3d.json}). */
    V3D_PACKAGE,
    /** Nothing recognised; the importer must still be asked (a Host may know better). */
    UNKNOWN,
    /** A verified YSM 3.0 {@code .mxc} asset container. */
    YSM_V3_CONTAINER
}
