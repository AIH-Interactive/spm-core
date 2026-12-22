package dev.spm.core.format.cpm;

import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.api.Skeleton;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable, host-neutral plan for the Modern (tom5454 CPM) RENDER_EFFECT declarations emitted by
 * {@code ModernEffectsCodec} into {@code ModelDocument.metadata().renderEffects.effects}. The plan
 * is pure data: no Minecraft class, model part, renderer, shader, texture or live
 * {@code ModelDefinition} is touched. Applying an effect (and resolving a cube id against a host
 * rig) stays with the host.
 *
 * <p>The JSON schema is exactly the one emitted by {@code ModernEffectsCodec}. All numbers are
 * kept as the codec emits them (no unit, axis, sign or angle conversion, and no merging of
 * different layers):
 * <ul>
 *   <li>{@code SCALE} is the per-cube legacy mesh scale: {@code mcScale = i16 / 682.0} (a float2
 *       in upstream) and {@code scale = varVec3 = (i16 / 682.0, i16 / 682.0, i16 / 682.0)}
 *       (upstream {@code cube.mcScale} and {@code cube.meshScale}, applied to one cube only).</li>
 *   <li>{@code MODEL_SCALE} is the <em>player root render scale</em>, a different layer:
 *       {@code pos = (i16 / 682.0, ...)} in Modern pixels, {@code rotation = i16 * (2 * PI / 65535.0)}
 *       per axis in radians, {@code scale = (i16 / 682.0, ...)}. Upstream
 *       {@code EffectModelScale} feeds {@code ScaleData.setRenderScale(pos, Rotation(rotation, false), scale)}
 *       for the whole player render; it is never folded into a cube's {@code SCALE}.</li>
 *   <li>{@code FIRST_PERSON_HAND} is the per-hand first-person render override stored by upstream
 *       in {@code def.fpLeftHand} / {@code def.fpRightHand}: each {@link PartTransform} keeps
 *       {@code pos} in pixels ({@code i16 / 682.0}), {@code rotation} in radians
 *       ({@code i16 * 2 * PI / 65535.0}) and {@code scale} as {@code i16 / 682.0}.</li>
 *   <li>{@code PLAYER_SCALE} is the deprecated player-body scale triple
 *       ({@code eyeHeight}, {@code hitboxWidth}, {@code hitboxHeight}) in blocks/vanilla units:
 *       each is {@code i16 / 100.0}. It is kept separately from {@code MODEL_SCALE}, {@code SCALE}
 *       and {@code SCALING}; the host owns any merge into its own scale state.</li>
 *   <li>{@code PER_FACE_UV}: {@code sx/sy/ex/ey} are the raw varInt texture-pixel coordinates
 *       (not normalized and not converted to atlas UV); {@code rotation} is the upstream
 *       {@code PerFaceUV.Rot} ordinal (0=ROT_0, 1=ROT_90, 2=ROT_180, 3=ROT_270). Only directions
 *       set in the wire mask appear in {@link PerFaceUv#faces()}; the map is in canonical
 *       up/down/north/south/east/west order.</li>
 *   <li>{@code UV_OVERFLOW}: {@code u/v} are raw varInt texture-unit values, not normalized.</li>
 *   <li>{@code COLOR}: {@code rgb} is the codec's 24-bit numeric {@code 0xRRGGBB}. It is not
 *       Core's {@code BonePose.colorsRgba} numeric {@code 0xAABBGGRR}; a host recolouring a bone
 *       must perform that conversion itself.</li>
 *   <li>{@code ITEM}: {@code slot} is the upstream {@code ItemSlot} enum ordinal emitted as an
 *       unsigned byte; {@code slotId} is the signed byte the codec writes with
 *       {@code (byte) in.u8()} (-128..127), preserved with that sign.</li>
 *   <li>{@code SCALING}: each {@link ScalingOption} keeps the raw unsigned-byte option ordinal
 *       (an index into upstream {@code ScalingOptions}) and {@code value = i16 / 682.0} (float2
 *       upstream). {@link #SCALING_OPTIONS} names the pinned enum order; unknown ordinals are
 *       preserved rather than rejected because the wire decoder accepts any byte.</li>
 *   <li>{@code COPY_TRANSFORM}: {@code fromCube}/{@code toCube} are cube ids, {@code mask} is the
 *       upstream {@code CopyTransform} bitfield as emitted by the codec (bits 0..2 position xyz,
 *       3..5 rotation xyz, 6..8 scale xyz, 9 hidden, 10 colour, 11 additive, 14 multiply present),
 *       and {@code multiply} is the decoded float32 widened to double, or {@code 1.0} when bit 14
 *       is clear. The mask is retained exactly as the codec emits it; upstream stores the field as
 *       a {@code short} (only bits 0..15 are consulted there), which the plan does not apply.</li>
 *   <li>The remaining cube effects ({@code GLOW}, {@code HIDE}, {@code SINGLE_TEX},
 *       {@code EXTRUDE}, {@code DISABLE_VANILLA}) carry their upstream varInt cube id only.
 *       {@code HIDE_SKULL} / {@code REMOVE_ARMOR_OFFSET} carry their decoded boolean flag;
 *       {@code REMOVE_BED_OFFSET} / {@code INVIS_GLOW} are markers with no payload.</li>
 * </ul>
 *
 * <p>Declaration order is retained by {@link #effects()} and by every per-kind list. The boolean
 * accessors are the effective upstream assignment semantics: {@link #hideSkull()} and
 * {@link #removeArmorOffset()} use the last declaration (default false), while
 * {@link #removeBedOffset()} and {@link #invisGlow()} are true when their marker occurs. Because
 * upstream applies effects in declaration order and some kinds replace shared state (for example
 * a {@code SCALING} declaration creates a new scale map), hosts should use {@link #effects()} when
 * order across kinds matters.
 *
 * <p>An unknown effect type (including the codec's {@code UNKNOWN_<ordinal>} spelling) is kept in
 * {@link #unknown()} and {@link #effects()} instead of failing the plan. Missing or wrongly typed
 * fields of a known effect raise {@link IllegalArgumentException} naming the JSON path. A missing
 * {@code metadata.renderEffects} yields an empty plan; a missing or malformed
 * {@code metadata.rootInfo} is tolerated as an empty {@link #rootPlan()}, so unrelated root
 * metadata never prevents the effects from being consumed.
 */
public final class ModernEffectPlan {
    /** Effect type names decoded by {@code ModernEffectsCodec}, in upstream enum order. */
    public static final List<String> EFFECT_TYPES = List.of("GLOW", "SCALE", "HIDE", "COLOR", "SINGLE_TEX",
            "PER_FACE_UV", "UV_OVERFLOW", "ITEM", "HIDE_SKULL", "REMOVE_ARMOR_OFFSET", "EXTRUDE",
            "PLAYER_SCALE", "MODEL_SCALE", "SCALING", "COPY_TRANSFORM", "FIRST_PERSON_HAND",
            "DISABLE_VANILLA", "REMOVE_BED_OFFSET", "INVIS_GLOW");
    /** Canonical face order used by {@code PerFaceUV.readFaces} (Direction ordinals up..west). */
    public static final List<String> DIRECTIONS = List.of("up", "down", "north", "south", "east", "west");

    /**
     * Names of upstream {@code ScalingOptions.VALUES} at pinned snapshot {@code 8cdeda4}; the
     * ordinal of a name is the value carried by {@link ScalingOption#option()}. This table is
     * metadata only: the plan never interprets or applies an option.
     */
    public static final List<String> SCALING_OPTIONS = List.of(
            "ENTITY", "EYE_HEIGHT", "HITBOX_WIDTH", "HITBOX_HEIGHT", "THIRD_PERSON", "VIEW_BOBBING",
            "MOTION", "STEP_HEIGHT", "FLIGHT_SPEED", "FALL_DAMAGE", "REACH", "MINING_SPEED",
            "ATTACK_SPEED", "ATTACK_KNOCKBACK", "ATTACK_DMG", "DEFENSE", "HEALTH", "MOB_VISIBILITY",
            "WIDTH", "HEIGHT", "JUMP_HEIGHT", "PROJECTILE_DMG", "EXPLOSION_DMG", "KNOCKBACK_RESIST",
            "SAFE_FALL_DISTANCE");

    /**
     * Names of upstream {@code ItemSlot.VALUES} at snapshot {@code 8cdeda4}; an {@code ITEM}
     * {@code slot} value is an ordinal into this table.
     */
    public static final List<String> ITEM_SLOTS = List.of("LEFT_HAND", "RIGHT_HAND", "HEAD", "ANY_SLOT",
            "TOOL_SLOT", "LEFT_SHOULDER", "RIGHT_SHOULDER", "API_SLOT");

    /** Names of upstream {@code PerFaceUV.Rot.VALUES}; an ordinal into this table is {@link FaceUv#rotation()}. */
    public static final List<String> FACE_ROTATIONS = List.of("ROT_0", "ROT_90", "ROT_180", "ROT_270");

    /** A finite three-component vector; components keep codec units (see the class documentation). */
    public record Vec3(double x, double y, double z) {
        public Vec3 {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("Vec3 components must be finite");
            }
        }
    }

    /**
     * A position / rotation / scale triple. Each component keeps codec units: {@code pos} and
     * {@code scale} are {@code i16 / 682.0} Modern-pixel values and {@code rotation} is
     * {@code i16 * 2 * PI / 65535.0} radians. Used for {@code FIRST_PERSON_HAND} hands.
     */
    public record PartTransform(Vec3 pos, Vec3 rotation, Vec3 scale) {
        public PartTransform {
            if (pos == null) throw new IllegalArgumentException("pos must not be null");
            if (rotation == null) throw new IllegalArgumentException("rotation must not be null");
            if (scale == null) throw new IllegalArgumentException("scale must not be null");
        }
    }

    /**
     * One face override of {@code PER_FACE_UV}.
     *
     * @param sx start U in raw texture pixels (codec varInt)
     * @param sy start V in raw texture pixels (codec varInt)
     * @param ex end U in raw texture pixels (codec varInt)
     * @param ey end V in raw texture pixels (codec varInt)
     * @param rotation upstream {@code PerFaceUV.Rot} ordinal 0..3 (ROT_0/90/180/270)
     */
    public record FaceUv(int sx, int sy, int ex, int ey, int rotation) {
        public FaceUv {
            if (sx < 0 || sy < 0 || ex < 0 || ey < 0) {
                throw new IllegalArgumentException("FaceUv coordinates must be non-negative raw texture pixels");
            }
            if (rotation < 0 || rotation > 3) {
                throw new IllegalArgumentException("FaceUv rotation must be an upstream Rot ordinal 0..3, got " + rotation);
            }
        }
    }

    /** One entry of a {@code SCALING} declaration: raw {@code ScalingOptions} ordinal and float2 value. */
    public record ScalingOption(int option, double value) {
        public ScalingOption {
            if (option < 0 || option > 255) {
                throw new IllegalArgumentException("ScalingOption option must be an unsigned byte ordinal 0..255, got " + option);
            }
            if (!Double.isFinite(value)) throw new IllegalArgumentException("ScalingOption value must be finite");
        }
    }

    /** Marker interface implemented by every declaration carried in {@link #effects()}. */
    public sealed interface Effect permits Glow, Scale, Hide, Color, SingleTexture, PerFaceUv, UvOverflow,
            ItemRenderer, HideSkull, RemoveArmorOffset, Extrude, PlayerScale, ModelScale, Scaling, CopyRule,
            FirstPersonHand, DisableVanilla, RemoveBedOffset, InvisGlow, UnknownEffect {}

    /** {@code GLOW}: upstream cube id (varInt). */
    public record Glow(int id) implements Effect {
        public Glow { checkCubeId(id, "id"); }
    }

    /**
     * {@code SCALE}: legacy per-cube mesh scale.
     *
     * @param id cube id (varInt)
     * @param mcScale {@code i16 / 682.0} (float2 upstream; becomes {@code cube.mcScale})
     * @param scale {@code meshScale} vector components, each {@code i16 / 682.0}
     */
    public record Scale(int id, double mcScale, Vec3 scale) implements Effect {
        public Scale {
            checkCubeId(id, "id");
            if (!Double.isFinite(mcScale)) throw new IllegalArgumentException("mcScale must be finite");
            if (scale == null) throw new IllegalArgumentException("scale must not be null");
        }
    }

    /** {@code HIDE}: upstream cube id (varInt). */
    public record Hide(int id) implements Effect {
        public Hide { checkCubeId(id, "id"); }
    }

    /** {@code COLOR}: cube id and the codec's 24-bit numeric {@code 0xRRGGBB}. */
    public record Color(int id, int rgb) implements Effect {
        public Color {
            checkCubeId(id, "id");
            if (rgb < 0 || rgb > 0xFFFFFF) throw new IllegalArgumentException("rgb must be a 24-bit 0xRRGGBB value, got " + rgb);
        }
    }

    /** {@code SINGLE_TEX}: upstream cube id (varInt). */
    public record SingleTexture(int id) implements Effect {
        public SingleTexture { checkCubeId(id, "id"); }
    }

    /**
     * {@code PER_FACE_UV}: cube id plus only the faces present in the wire mask. The map is an
     * immutable defensive copy in canonical up/down/north/south/east/west order; absent directions
     * mean "no override" and are not present in the map. Coordinates and rotation are unmodified
     * raw codec values (see {@link FaceUv}).
     */
    public record PerFaceUv(int id, Map<String, FaceUv> faces) implements Effect {
        public PerFaceUv {
            checkCubeId(id, "id");
            faces = canonicalFaces(faces);
        }
    }

    /** {@code UV_OVERFLOW}: cube id plus raw varInt texture-unit u/v. */
    public record UvOverflow(int id, int u, int v) implements Effect {
        public UvOverflow {
            checkCubeId(id, "id");
            if (u < 0 || v < 0) throw new IllegalArgumentException("UV overflow u/v must be non-negative raw texture units");
        }
    }

    /**
     * {@code ITEM}: places an item renderer on a cube.
     *
     * @param cubeId upstream cube id (the codec's {@code id})
     * @param slot upstream {@code ItemSlot} enum ordinal emitted as an unsigned byte 0..255
     * @param slotId signed byte decoded by the codec, -128..127
     */
    public record ItemRenderer(int cubeId, int slot, int slotId) implements Effect {
        public ItemRenderer {
            checkCubeId(cubeId, "cubeId");
            if (slot < 0 || slot > 255) throw new IllegalArgumentException("slot must be an unsigned byte ordinal 0..255, got " + slot);
            if (slotId < Byte.MIN_VALUE || slotId > Byte.MAX_VALUE) {
                throw new IllegalArgumentException("slotId must be a signed byte -128..127, got " + slotId);
            }
        }
    }

    /** {@code HIDE_SKULL}: upstream {@code def.hideHeadIfSkull} assignment. */
    public record HideSkull(boolean flag) implements Effect {}

    /** {@code REMOVE_ARMOR_OFFSET}: upstream {@code def.removeArmorOffset} assignment. */
    public record RemoveArmorOffset(boolean flag) implements Effect {}

    /** {@code EXTRUDE}: upstream cube id (varInt). */
    public record Extrude(int id) implements Effect {
        public Extrude { checkCubeId(id, "id"); }
    }

    /**
     * {@code PLAYER_SCALE}: deprecated eye height / hitbox width / hitbox height, each decoded as
     * {@code i16 / 100.0}. Kept as its own triple, separate from all other scale layers.
     */
    public record PlayerScale(double eyeHeight, double hitboxWidth, double hitboxHeight) implements Effect {
        public PlayerScale {
            if (!Double.isFinite(eyeHeight) || !Double.isFinite(hitboxWidth) || !Double.isFinite(hitboxHeight)) {
                throw new IllegalArgumentException("PlayerScale values must be finite");
            }
        }
    }

    /**
     * {@code MODEL_SCALE}: whole-player root render scale.
     *
     * @param pos root render offset in Modern pixels ({@code i16 / 682.0})
     * @param rotation root render rotation in radians ({@code i16 * 2 * PI / 65535.0})
     * @param scale root render scale ({@code i16 / 682.0})
     */
    public record ModelScale(Vec3 pos, Vec3 rotation, Vec3 scale) implements Effect {
        public ModelScale {
            if (pos == null) throw new IllegalArgumentException("pos must not be null");
            if (rotation == null) throw new IllegalArgumentException("rotation must not be null");
            if (scale == null) throw new IllegalArgumentException("scale must not be null");
        }
    }

    /**
     * {@code SCALING}: one declaration's option list, immutable and in wire order. The top-level
     * {@link ModernEffectPlan#scalingOptions()} flattens these lists; use this record (or
     * {@link #effects()}) to preserve declaration boundaries, since upstream replaces the scale
     * option map per declared effect.
     */
    public record Scaling(List<ScalingOption> options) implements Effect {
        public Scaling {
            if (options == null) throw new IllegalArgumentException("options must not be null");
            var copy = new ArrayList<ScalingOption>(options.size());
            for (ScalingOption option : options) {
                if (option == null) throw new IllegalArgumentException("options must not contain null");
                copy.add(option);
            }
            options = List.copyOf(copy);
        }
    }

    /**
     * {@code COPY_TRANSFORM}: post-animation copy rule between two cubes.
     *
     * @param fromCube source cube id (upstream {@code from})
     * @param toCube target cube id (upstream {@code to})
     * @param mask upstream bitfield, preserved as the codec emits it (see class documentation)
     * @param multiply decoded float32 multiplier widened to double, or 1.0 when bit 14 is clear
     */
    public record CopyRule(int fromCube, int toCube, int mask, double multiply) implements Effect {
        public CopyRule {
            checkCubeId(fromCube, "fromCube");
            checkCubeId(toCube, "toCube");
            if (mask < 0) throw new IllegalArgumentException("mask must be a non-negative 32-bit mask, got " + mask);
            if (!Double.isFinite(multiply)) throw new IllegalArgumentException("multiply must be finite");
        }
        /** True when bit 14 (the upstream multiply-present flag) is set. */
        public boolean hasMultiplier() { return (mask & (1 << 14)) != 0; }
    }

    /** {@code FIRST_PERSON_HAND}: both decoded hand render overrides. */
    public record FirstPersonHand(PartTransform left, PartTransform right) implements Effect {
        public FirstPersonHand {
            if (left == null) throw new IllegalArgumentException("left must not be null");
            if (right == null) throw new IllegalArgumentException("right must not be null");
        }
    }

    /** {@code DISABLE_VANILLA}: upstream cube id (varInt). */
    public record DisableVanilla(int id) implements Effect {
        public DisableVanilla { checkCubeId(id, "id"); }
    }

    /** {@code REMOVE_BED_OFFSET}: marker; upstream sets {@code def.removeBedOffset = true}. */
    public record RemoveBedOffset() implements Effect {}

    /** {@code INVIS_GLOW}: marker; upstream sets {@code def.enableInvisGlow = true}. */
    public record InvisGlow() implements Effect {}

    /** An unrecognised type name such as {@code FUTURE_EFFECT} or the codec's {@code UNKNOWN_19}; raw spelling. */
    public record UnknownEffect(String type) implements Effect {
        public UnknownEffect {
            if (type == null) throw new IllegalArgumentException("unknown effect type must not be null");
        }
    }

    private final List<Effect> effects;
    private final ModernRootPlan rootPlan;
    private final List<Glow> glows;
    private final List<Scale> scales;
    private final List<Hide> hides;
    private final List<Color> colors;
    private final List<SingleTexture> singleTexture;
    private final List<PerFaceUv> perFaceUv;
    private final List<UvOverflow> uvOverflow;
    private final List<ItemRenderer> itemRenderers;
    private final List<Extrude> extrudes;
    private final List<PlayerScale> playerScales;
    private final List<ModelScale> modelScales;
    private final List<Scaling> scalings;
    private final List<ScalingOption> scalingOptions;
    private final List<CopyRule> copyRules;
    private final List<FirstPersonHand> firstPersonHands;
    private final List<DisableVanilla> disableVanilla;
    private final List<UnknownEffect> unknown;
    private final boolean hideSkull;
    private final boolean removeArmorOffset;
    private final boolean removeBedOffset;
    private final boolean invisGlow;

    private ModernEffectPlan(List<Effect> effects, ModernRootPlan rootPlan) {
        this.effects = List.copyOf(effects);
        if (rootPlan == null) throw new IllegalArgumentException("rootPlan must not be null");
        this.rootPlan = rootPlan;
        var glowList = new ArrayList<Glow>();
        var scaleList = new ArrayList<Scale>();
        var hideList = new ArrayList<Hide>();
        var colorList = new ArrayList<Color>();
        var singleTextureList = new ArrayList<SingleTexture>();
        var perFaceUvList = new ArrayList<PerFaceUv>();
        var uvOverflowList = new ArrayList<UvOverflow>();
        var itemRendererList = new ArrayList<ItemRenderer>();
        var extrudeList = new ArrayList<Extrude>();
        var playerScaleList = new ArrayList<PlayerScale>();
        var modelScaleList = new ArrayList<ModelScale>();
        var scalingList = new ArrayList<Scaling>();
        var scalingOptionList = new ArrayList<ScalingOption>();
        var copyRuleList = new ArrayList<CopyRule>();
        var firstPersonHandList = new ArrayList<FirstPersonHand>();
        var disableVanillaList = new ArrayList<DisableVanilla>();
        var unknownList = new ArrayList<UnknownEffect>();
        boolean effectiveHideSkull = false;
        boolean effectiveRemoveArmorOffset = false;
        boolean effectiveRemoveBedOffset = false;
        boolean effectiveInvisGlow = false;
        for (Effect effect : this.effects) {
            if (effect instanceof Glow e) glowList.add(e);
            else if (effect instanceof Scale e) scaleList.add(e);
            else if (effect instanceof Hide e) hideList.add(e);
            else if (effect instanceof Color e) colorList.add(e);
            else if (effect instanceof SingleTexture e) singleTextureList.add(e);
            else if (effect instanceof PerFaceUv e) perFaceUvList.add(e);
            else if (effect instanceof UvOverflow e) uvOverflowList.add(e);
            else if (effect instanceof ItemRenderer e) itemRendererList.add(e);
            else if (effect instanceof Extrude e) extrudeList.add(e);
            else if (effect instanceof PlayerScale e) playerScaleList.add(e);
            else if (effect instanceof ModelScale e) modelScaleList.add(e);
            else if (effect instanceof Scaling e) {
                scalingList.add(e);
                scalingOptionList.addAll(e.options());
            } else if (effect instanceof CopyRule e) copyRuleList.add(e);
            else if (effect instanceof FirstPersonHand e) firstPersonHandList.add(e);
            else if (effect instanceof DisableVanilla e) disableVanillaList.add(e);
            else if (effect instanceof HideSkull e) effectiveHideSkull = e.flag();
            else if (effect instanceof RemoveArmorOffset e) effectiveRemoveArmorOffset = e.flag();
            else if (effect instanceof RemoveBedOffset) effectiveRemoveBedOffset = true;
            else if (effect instanceof InvisGlow) effectiveInvisGlow = true;
            else if (effect instanceof UnknownEffect e) unknownList.add(e);
            else throw new IllegalStateException("Unhandled effect declaration: " + effect);
        }
        this.glows = List.copyOf(glowList);
        this.scales = List.copyOf(scaleList);
        this.hides = List.copyOf(hideList);
        this.colors = List.copyOf(colorList);
        this.singleTexture = List.copyOf(singleTextureList);
        this.perFaceUv = List.copyOf(perFaceUvList);
        this.uvOverflow = List.copyOf(uvOverflowList);
        this.itemRenderers = List.copyOf(itemRendererList);
        this.extrudes = List.copyOf(extrudeList);
        this.playerScales = List.copyOf(playerScaleList);
        this.modelScales = List.copyOf(modelScaleList);
        this.scalings = List.copyOf(scalingList);
        this.scalingOptions = List.copyOf(scalingOptionList);
        this.copyRules = List.copyOf(copyRuleList);
        this.firstPersonHands = List.copyOf(firstPersonHandList);
        this.disableVanilla = List.copyOf(disableVanillaList);
        this.unknown = List.copyOf(unknownList);
        this.hideSkull = effectiveHideSkull;
        this.removeArmorOffset = effectiveRemoveArmorOffset;
        this.removeBedOffset = effectiveRemoveBedOffset;
        this.invisGlow = effectiveInvisGlow;
    }

    /**
     * Parses {@code document.metadata().renderEffects} and {@code metadata.rootInfo}. The
     * {@code ROOT_INFO} bindings are resolved against {@code document.skeleton()}; a missing or
     * malformed {@code rootInfo} is tolerated as an empty root plan and never fails the effects.
     */
    public static ModernEffectPlan parse(ModelDocument document) {
        if (document == null) throw new IllegalArgumentException("document must not be null");
        return parse(document.metadata(), document.skeleton());
    }

    /** Parses {@code metadata.renderEffects} without a skeleton (root bindings stay unresolved). */
    public static ModernEffectPlan parse(JsonObject metadata) {
        return parse(metadata, null);
    }

    /**
     * Parses {@code metadata.renderEffects} and, tolerantly, {@code metadata.rootInfo}.
     *
     * @throws IllegalArgumentException if metadata or any known effect is malformed; messages
     *                                  name the offending JSON path and field
     */
    public static ModernEffectPlan parse(JsonObject metadata, Skeleton skeleton) {
        if (metadata == null) throw new IllegalArgumentException("metadata must not be null");
        ModernRootPlan roots = tolerantRootPlan(metadata, skeleton);
        JsonValue holderRaw = metadata.get("renderEffects");
        if (holderRaw == null) return new ModernEffectPlan(List.of(), roots);
        if (!(holderRaw instanceof JsonObject holder)) {
            throw new IllegalArgumentException("metadata.renderEffects must be a JsonObject");
        }
        JsonValue effectsRaw = holder.get("effects");
        if (effectsRaw == null) throw new IllegalArgumentException("metadata.renderEffects.effects is required");
        if (!(effectsRaw instanceof JsonArray array)) {
            throw new IllegalArgumentException("metadata.renderEffects.effects must be a JsonArray");
        }
        List<JsonValue> values = array.values();
        var effects = new ArrayList<Effect>(values.size());
        for (int i = 0; i < values.size(); i++) {
            String path = "metadata.renderEffects.effects[" + i + "]";
            if (!(values.get(i) instanceof JsonObject effect)) {
                throw new IllegalArgumentException(path + " must be a JsonObject");
            }
            effects.add(parseEffect(effect, path));
        }
        return new ModernEffectPlan(effects, roots);
    }

    /** All effect declarations in wire order; immutable. Order across kinds is preserved here. */
    public List<Effect> effects() { return effects; }

    /**
     * {@code ROOT_INFO} bindings carried alongside the effects, via {@code ModernRootPlan}.
     * Empty when {@code rootInfo} is absent or malformed (never throws for malformed rootInfo).
     * Resolved bone indices are populated when parsed through {@link #parse(ModelDocument)} or
     * when a skeleton is supplied.
     */
    public ModernRootPlan rootPlan() { return rootPlan; }

    /** Alias for {@link #rootPlan()}. */
    public ModernRootPlan roots() { return rootPlan; }

    public List<Glow> glows() { return glows; }
    /** {@code SCALE} declarations in wire order (per-cube legacy mesh scale). */
    public List<Scale> scales() { return scales; }
    public List<Hide> hides() { return hides; }
    public List<Color> colors() { return colors; }
    public List<SingleTexture> singleTexture() { return singleTexture; }
    public List<PerFaceUv> perFaceUv() { return perFaceUv; }
    public List<UvOverflow> uvOverflow() { return uvOverflow; }
    public List<ItemRenderer> itemRenderers() { return itemRenderers; }
    public List<Extrude> extrudes() { return extrudes; }
    public List<PlayerScale> playerScales() { return playerScales; }
    /** {@code MODEL_SCALE} declarations in wire order (whole-player root render scale). */
    public List<ModelScale> modelScales() { return modelScales; }
    /** {@code SCALING} declarations grouped per effect; use this to preserve declaration boundaries. */
    public List<Scaling> scalings() { return scalings; }
    /** All {@link ScalingOption}s flattened across {@code SCALING} declarations, in wire order. */
    public List<ScalingOption> scalingOptions() { return scalingOptions; }
    public List<CopyRule> copyRules() { return copyRules; }
    public List<FirstPersonHand> firstPersonHands() { return firstPersonHands; }
    public List<DisableVanilla> disableVanilla() { return disableVanilla; }
    public List<UnknownEffect> unknown() { return unknown; }

    /** Effective {@code def.hideHeadIfSkull}: last {@code HIDE_SKULL} flag, or false if absent. */
    public boolean hideSkull() { return hideSkull; }
    /** Effective {@code def.removeArmorOffset}: last {@code REMOVE_ARMOR_OFFSET} flag, or false if absent. */
    public boolean removeArmorOffset() { return removeArmorOffset; }
    /** True when at least one {@code REMOVE_BED_OFFSET} marker is declared. */
    public boolean removeBedOffset() { return removeBedOffset; }
    /** True when at least one {@code INVIS_GLOW} marker is declared. */
    public boolean invisGlow() { return invisGlow; }

    /** Number of declarations retained in {@link #effects()}, including unknown ones. */
    public int size() { return effects.size(); }
    /** True when there are no effect declarations (root bindings may still be present). */
    public boolean isEmpty() { return effects.isEmpty(); }

    /**
     * Name of upstream {@code ScalingOptions} ordinal from the pinned table, or
     * {@code UNKNOWN_<ordinal>} for an ordinal outside it. Never throws.
     */
    public static String scalingOptionName(int option) {
        return option >= 0 && option < SCALING_OPTIONS.size() ? SCALING_OPTIONS.get(option) : "UNKNOWN_" + option;
    }

    @Override public boolean equals(Object other) {
        return other instanceof ModernEffectPlan plan
                && effects.equals(plan.effects)
                && rootPlan.equals(plan.rootPlan);
    }

    @Override public int hashCode() {
        return Objects.hash(effects, rootPlan);
    }

    @Override public String toString() {
        return "ModernEffectPlan[effects=" + effects + ", rootPlan=" + rootPlan.bindings() + "]";
    }

    private static ModernRootPlan tolerantRootPlan(JsonObject metadata, Skeleton skeleton) {
        try {
            return ModernRootPlan.parse(metadata, skeleton);
        } catch (IllegalArgumentException malformed) {
            return ModernRootPlan.parse(new JsonObject(Map.of()), skeleton);
        }
    }

    private static Effect parseEffect(JsonObject effect, String path) {
        String type = requireString(effect, "type", path);
        return switch (type) {
            case "GLOW" -> new Glow(requireCubeId(effect, "id", path));
            case "SCALE" -> new Scale(requireCubeId(effect, "id", path),
                    requireFiniteNumber(effect, "mcScale", path), vector(effect, "scale", path));
            case "HIDE" -> new Hide(requireCubeId(effect, "id", path));
            case "COLOR" -> new Color(requireCubeId(effect, "id", path),
                    requireInteger(effect, "rgb", path, 0, 0xFFFFFF));
            case "SINGLE_TEX" -> new SingleTexture(requireCubeId(effect, "id", path));
            case "PER_FACE_UV" -> parsePerFaceUv(effect, path);
            case "UV_OVERFLOW" -> new UvOverflow(requireCubeId(effect, "id", path),
                    requireInteger(effect, "u", path, 0, Integer.MAX_VALUE),
                    requireInteger(effect, "v", path, 0, Integer.MAX_VALUE));
            case "ITEM" -> new ItemRenderer(requireCubeId(effect, "id", path),
                    requireInteger(effect, "slot", path, 0, 255),
                    requireInteger(effect, "slotId", path, Byte.MIN_VALUE, Byte.MAX_VALUE));
            case "HIDE_SKULL" -> new HideSkull(requireBoolean(effect, "flag", path));
            case "REMOVE_ARMOR_OFFSET" -> new RemoveArmorOffset(requireBoolean(effect, "flag", path));
            case "EXTRUDE" -> new Extrude(requireCubeId(effect, "id", path));
            case "PLAYER_SCALE" -> new PlayerScale(requireFiniteNumber(effect, "eyeHeight", path),
                    requireFiniteNumber(effect, "hitboxWidth", path),
                    requireFiniteNumber(effect, "hitboxHeight", path));
            case "MODEL_SCALE" -> new ModelScale(vector(effect, "pos", path),
                    vector(effect, "rotation", path), vector(effect, "scale", path));
            case "SCALING" -> new Scaling(parseOptions(effect, path));
            case "COPY_TRANSFORM" -> new CopyRule(requireCubeId(effect, "from", path),
                    requireCubeId(effect, "to", path),
                    requireInteger(effect, "copy", path, 0, Integer.MAX_VALUE),
                    requireFiniteNumber(effect, "multiply", path));
            case "FIRST_PERSON_HAND" -> parseFirstPersonHand(effect, path);
            case "DISABLE_VANILLA" -> new DisableVanilla(requireCubeId(effect, "id", path));
            case "REMOVE_BED_OFFSET" -> new RemoveBedOffset();
            case "INVIS_GLOW" -> new InvisGlow();
            default -> new UnknownEffect(type);
        };
    }

    private static PerFaceUv parsePerFaceUv(JsonObject effect, String path) {
        int id = requireCubeId(effect, "id", path);
        JsonObject faces = requireObject(effect, "faces", path);
        String facesPath = path + ".faces";
        var parsed = new LinkedHashMap<String, FaceUv>();
        for (int i = 0; i < faces.size(); i++) {
            String rawDirection = faces.key(i);
            String direction = canonicalDirection(rawDirection, facesPath);
            if (parsed.containsKey(direction)) {
                throw new IllegalArgumentException(facesPath + " declares direction '" + direction + "' more than once");
            }
            String facePath = facesPath + "." + rawDirection;
            JsonValue rawFace = faces.value(i);
            if (!(rawFace instanceof JsonObject face)) {
                throw new IllegalArgumentException(facePath + " must be a JsonObject");
            }
            parsed.put(direction, new FaceUv(
                    requireInteger(face, "sx", facePath, 0, Integer.MAX_VALUE),
                    requireInteger(face, "sy", facePath, 0, Integer.MAX_VALUE),
                    requireInteger(face, "ex", facePath, 0, Integer.MAX_VALUE),
                    requireInteger(face, "ey", facePath, 0, Integer.MAX_VALUE),
                    requireInteger(face, "rotation", facePath, 0, 3)));
        }
        return new PerFaceUv(id, parsed);
    }

    private static List<ScalingOption> parseOptions(JsonObject effect, String path) {
        JsonArray array = requireArray(effect, "options", path);
        List<JsonValue> values = array.values();
        var options = new ArrayList<ScalingOption>(values.size());
        for (int i = 0; i < values.size(); i++) {
            String optionPath = path + ".options[" + i + "]";
            if (!(values.get(i) instanceof JsonObject option)) {
                throw new IllegalArgumentException(optionPath + " must be a JsonObject");
            }
            options.add(new ScalingOption(
                    requireInteger(option, "option", optionPath, 0, 255),
                    requireFiniteNumber(option, "value", optionPath)));
        }
        return options;
    }

    private static FirstPersonHand parseFirstPersonHand(JsonObject effect, String path) {
        JsonObject hands = requireObject(effect, "hands", path);
        String handsPath = path + ".hands";
        PartTransform left = parsePartTransform(requireObject(hands, "left", handsPath), handsPath + ".left");
        PartTransform right = parsePartTransform(requireObject(hands, "right", handsPath), handsPath + ".right");
        return new FirstPersonHand(left, right);
    }

    private static PartTransform parsePartTransform(JsonObject object, String path) {
        return new PartTransform(vector(object, "pos", path), vector(object, "rotation", path),
                vector(object, "scale", path));
    }

    private static String requireString(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonString value)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonString");
        }
        return value.value();
    }

    private static boolean requireBoolean(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonBoolean value)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonBoolean");
        }
        return value.value();
    }

    private static double requireFiniteNumber(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonNumber value)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonNumber");
        }
        double number = value.value();
        if (!Double.isFinite(number)) throw new IllegalArgumentException(path + "." + field + " must be finite");
        return number;
    }

    private static JsonObject requireObject(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonObject value)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonObject");
        }
        return value;
    }

    private static JsonArray requireArray(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonArray value)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonArray");
        }
        return value;
    }

    private static int requireInteger(JsonObject object, String field, String path, int min, int max) {
        double value = requireFiniteNumber(object, field, path);
        if (value != Math.rint(value) || value < min || value > max) {
            throw new IllegalArgumentException(path + "." + field + " must be an integer in [" + min + ", " + max
                    + "], got " + value);
        }
        return (int) value;
    }

    private static int requireCubeId(JsonObject object, String field, String path) {
        int id = requireInteger(object, field, path, 0, Integer.MAX_VALUE);
        checkCubeId(id, path + "." + field);
        return id;
    }

    private static Vec3 vector(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonArray array)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonArray of three finite numbers");
        }
        List<JsonValue> values = array.values();
        if (values.size() != 3) {
            throw new IllegalArgumentException(path + "." + field
                    + " must contain exactly 3 components, got " + values.size());
        }
        double[] components = new double[3];
        for (int i = 0; i < 3; i++) {
            if (!(values.get(i) instanceof JsonNumber number)) {
                throw new IllegalArgumentException(path + "." + field + "[" + i + "] must be a JsonNumber");
            }
            double value = number.value();
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException(path + "." + field + "[" + i + "] must be finite");
            }
            components[i] = value;
        }
        return new Vec3(components[0], components[1], components[2]);
    }

    private static void checkCubeId(int id, String name) {
        if (id < 0) throw new IllegalArgumentException(name + " must be a non-negative cube id, got " + id);
    }

    private static String canonicalDirection(String rawDirection, String path) {
        if (rawDirection == null) throw new IllegalArgumentException(path + " has a null face direction");
        String direction = rawDirection.toLowerCase(Locale.ROOT);
        if (!DIRECTIONS.contains(direction)) {
            throw new IllegalArgumentException(path + " has unknown face direction '" + rawDirection
                    + "'; expected one of " + DIRECTIONS);
        }
        return direction;
    }

    private static Map<String, FaceUv> canonicalFaces(Map<String, FaceUv> faces) {
        if (faces == null) throw new IllegalArgumentException("faces must not be null");
        var normalized = new LinkedHashMap<String, FaceUv>();
        for (Map.Entry<String, FaceUv> entry : faces.entrySet()) {
            if (entry == null) throw new IllegalArgumentException("faces must not contain null entries");
            String direction = canonicalDirection(entry.getKey(), "faces");
            FaceUv face = entry.getValue();
            if (face == null) throw new IllegalArgumentException("faces." + direction + " must not be null");
            if (normalized.put(direction, face) != null) {
                throw new IllegalArgumentException("faces declares direction '" + direction + "' more than once");
            }
        }
        var ordered = new LinkedHashMap<String, FaceUv>();
        for (String direction : DIRECTIONS) {
            FaceUv face = normalized.get(direction);
            if (face != null) ordered.put(direction, face);
        }
        return Collections.unmodifiableMap(ordered);
    }
}
