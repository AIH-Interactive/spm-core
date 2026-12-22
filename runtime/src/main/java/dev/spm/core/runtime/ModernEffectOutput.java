package dev.spm.core.runtime;

import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.format.cpm.ModernEffectPlan;
import dev.spm.core.format.cpm.ModernEffectPlan.*;
import dev.spm.core.format.cpm.ModernRootPlan;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Immutable model-level render-effect output of one {@link ModernSession}.
 *
 * <p>The wrapped {@link ModernEffectPlan} is the complete declaration set parsed from the
 * document (including its root bindings). Modern animation channels only drive per-cube
 * position, rotation, colour, scale and visibility, which stay on {@code ModernSession.Frame}'s
 * {@code BonePose}; the model-level declarations below are therefore static for the lifetime of
 * a session and the same snapshot is exposed for every committed sample. Applying the plan to a
 * renderer, including interactions between the scale layers, stays with the host.
 *
 * <p>Repeated declarations are all retained by {@link #plan()} and by the plural accessors,
 * which delegate unchanged to the plan. The singular optional accessors name the declaration a
 * host applies last in wire order: {@code modelScales()}, {@code playerScales()} and
 * {@code firstPersonHands()} each write one state slot, so their optional accessors return the
 * last entry. A {@code SCALING} declaration replaces the complete scaling map, so
 * {@link #scaling()} returns the last declaration and {@link #activeScalingOptions()} returns
 * only that declaration's options (empty for an empty last declaration).
 * {@link #scalingOptions()} and all plural accessors instead report the raw plan view: every
 * declaration, with {@code scalingOptions()} flattened in wire order. {@code ITEM} assigns one
 * renderer to one cube, so {@link #itemRenderer(int)} returns the last declaration for that cube.
 * These are plan-value helpers, not a merged renderer state or a simulation of the upstream
 * apply loop. No unit conversion, default vanilla geometry or animation is inferred here:
 * values keep the codec units documented on {@code ModernEffectPlan}.
 */
public record ModernEffectOutput(ModernEffectPlan plan) {
    private static final ModernEffectOutput EMPTY =
            new ModernEffectOutput(ModernEffectPlan.parse(new JsonObject(Map.of())));

    public ModernEffectOutput {
        if (plan == null) throw new IllegalArgumentException("plan must not be null");
    }

    /** An output with an empty effect list and an empty root plan (the malformed-plan fallback). */
    public static ModernEffectOutput empty() { return EMPTY; }

    /** All declarations in wire order, including unknown ones; immutable. */
    public List<Effect> effects() { return plan.effects(); }
    /** Number of declarations retained in {@link #effects()}. */
    public int size() { return plan.size(); }
    /** True when there are no effect declarations. */
    public boolean isEmpty() { return plan.isEmpty(); }
    /** ROOT_INFO bindings carried alongside the effects. */
    public ModernRootPlan rootPlan() { return plan.rootPlan(); }
    public ModernRootPlan roots() { return plan.rootPlan(); }

    public List<Glow> glows() { return plan.glows(); }
    /** Legacy per-cube {@code SCALE} declarations, separate from {@link #modelScales()}. */
    public List<Scale> scales() { return plan.scales(); }
    public List<Hide> hides() { return plan.hides(); }
    public List<Color> colors() { return plan.colors(); }
    public List<SingleTexture> singleTexture() { return plan.singleTexture(); }
    public List<PerFaceUv> perFaceUv() { return plan.perFaceUv(); }
    public List<UvOverflow> uvOverflow() { return plan.uvOverflow(); }
    public List<Extrude> extrudes() { return plan.extrudes(); }
    public List<DisableVanilla> disableVanilla() { return plan.disableVanilla(); }
    public List<UnknownEffect> unknown() { return plan.unknown(); }

    /** All {@code MODEL_SCALE} declarations in wire order. */
    public List<ModelScale> modelScales() { return plan.modelScales(); }
    /** The last declared {@code MODEL_SCALE} (whole-player render pos/rotation/scale), if any. */
    public Optional<ModelScale> modelScale() { return last(plan.modelScales()); }

    /** All {@code PLAYER_SCALE} declarations in wire order. */
    public List<PlayerScale> playerScales() { return plan.playerScales(); }
    /** The last declared deprecated player-body scale triple (eye height, hitbox width/height). */
    public Optional<PlayerScale> playerScale() { return last(plan.playerScales()); }

    /** All {@code FIRST_PERSON_HAND} declarations in wire order (each carries both hands). */
    public List<FirstPersonHand> firstPersonHands() { return plan.firstPersonHands(); }
    /** The last declared first-person left/right hand override, if any. */
    public Optional<FirstPersonHand> firstPersonHand() { return last(plan.firstPersonHands()); }

    /** All {@code ITEM} declarations in wire order (one item renderer per declaration). */
    public List<ItemRenderer> itemRenderers() { return plan.itemRenderers(); }
    /** The item renderer in effect for {@code cubeId}: the last declaration targeting that cube. */
    public Optional<ItemRenderer> itemRenderer(int cubeId) {
        var list = plan.itemRenderers();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).cubeId() == cubeId) return Optional.of(list.get(i));
        }
        return Optional.empty();
    }

    /** All {@code SCALING} declarations, preserving their declaration boundaries. */
    public List<Scaling> scalings() { return plan.scalings(); }
    /** The last {@code SCALING} declaration (the one whose map replaces earlier maps), if any. */
    public Optional<Scaling> scaling() { return last(plan.scalings()); }
    /**
     * Raw options of the last declared {@code SCALING}, in its wire order: the map a host would
     * install last, without merging it with earlier declarations. Empty when there is no
     * declaration or the last declaration lists no options.
     */
    public List<ScalingOption> activeScalingOptions() {
        var active = scaling();
        return active.isPresent() ? active.get().options() : List.of();
    }
    /** Every option of every {@code SCALING} declaration, flattened in wire order; delegates to the plan. */
    public List<ScalingOption> scalingOptions() { return plan.scalingOptions(); }

    /** All {@code COPY_TRANSFORM} rules in wire order. The session applies them to each pose. */
    public List<CopyRule> copyRules() { return plan.copyRules(); }

    /** Effective {@code HIDE_SKULL} flag: last declaration, or false when absent. */
    public boolean hideSkull() { return plan.hideSkull(); }
    /** Effective {@code REMOVE_ARMOR_OFFSET} flag: last declaration, or false when absent. */
    public boolean removeArmorOffset() { return plan.removeArmorOffset(); }
    /** True when a {@code REMOVE_BED_OFFSET} marker is declared. */
    public boolean removeBedOffset() { return plan.removeBedOffset(); }
    /** True when an {@code INVIS_GLOW} marker is declared. */
    public boolean invisGlow() { return plan.invisGlow(); }

    private static <T> Optional<T> last(List<T> values) {
        return values.isEmpty() ? Optional.empty() : Optional.of(values.get(values.size() - 1));
    }
}
