package dev.spm.core.api.action;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Capability matrix gate (§2.4 & §4.1):
 * locks the exact required action tables for YSM, BBMODEL and FIGURA and checks that
 * each binder + resolver actually resolves every required ID.
 */
class FormatBinderMatrixTest {

    private static final Set<ActionId> LOCOMOTION_IDS = Set.of(
            ActionId.of("action.idle"),
            ActionId.of("action.walk"),
            ActionId.of("action.run"),
            ActionId.of("action.jump"),
            ActionId.of("action.fly"),
            ActionId.of("action.elytra_fly"),
            ActionId.of("action.swim"),
            ActionId.of("action.swim_stand"),
            ActionId.of("action.sneak"),
            ActionId.of("action.sneaking"),
            ActionId.of("action.climb"),
            ActionId.of("action.climbing"),
            ActionId.of("action.ladder_up"),
            ActionId.of("action.ladder_stillness"),
            ActionId.of("action.ladder_down"));

    private static final Set<ActionId> BODY_POSE_IDS = Set.of(
            ActionId.of("action.death"),
            ActionId.of("action.riptide"),
            ActionId.of("action.sleep"),
            ActionId.of("action.attacked"),
            ActionId.of("action.sit"),
            ActionId.of("action.ride"),
            ActionId.of("action.ride_pig"),
            ActionId.of("action.boat"));

    private static final Set<ActionId> ITEM_IDS = union(
            Set.of(
                    ActionId.of("action.item_hold:sword"),
                    ActionId.of("action.item_hold:axe"),
                    ActionId.of("action.item_hold:pickaxe"),
                    ActionId.of("action.item_hold:shovel"),
                    ActionId.of("action.item_hold:hoe"),
                    ActionId.of("action.item_hold:bow"),
                    ActionId.of("action.item_hold:crossbow"),
                    ActionId.of("action.item_hold:charged_crossbow"),
                    ActionId.of("action.item_hold:shield"),
                    ActionId.of("action.item_hold:trident"),
                    ActionId.of("action.item_hold:spear"),
                    ActionId.of("action.item_hold:lance"),
                    ActionId.of("action.item_hold:mace"),
                    ActionId.of("action.item_hold:fishing"),
                    ActionId.of("action.item_hold:throwable_potion"),
                    ActionId.of("action.item_hold:generic"),
                    ActionId.of("action.item_hold:empty"),
                    ActionId.of("action.lance_hold"),
                    ActionId.of("action.lance_ride_hold")),
            Set.of(
                    ActionId.of("action.item_use:eat"),
                    ActionId.of("action.item_use:drink"),
                    ActionId.of("action.item_use:bow"),
                    ActionId.of("action.item_use:crossbow"),
                    ActionId.of("action.item_use:spyglass"),
                    ActionId.of("action.item_use:block"),
                    ActionId.of("action.item_use:brush"),
                    ActionId.of("action.item_use:toot"),
                    ActionId.of("action.item_use:spear"),
                    ActionId.of("action.item_use:lance"),
                    ActionId.of("action.item_use:trident"),
                    ActionId.of("action.item_use:mace"),
                    ActionId.of("action.item_use:fishing"),
                    ActionId.of("action.item_use:generic"),
                    ActionId.of("action.lance_charge"),
                    ActionId.of("action.lance_lunge"),
                    ActionId.of("action.lance_ride_charge"),
                    ActionId.of("action.lance_fall_flying_charge")),
            Set.of(
                    ActionId.of("action.item_swing:sword"),
                    ActionId.of("action.item_swing:axe"),
                    ActionId.of("action.item_swing:pickaxe"),
                    ActionId.of("action.item_swing:shovel"),
                    ActionId.of("action.item_swing:hoe"),
                    ActionId.of("action.item_swing:mace"),
                    ActionId.of("action.item_swing:lance"),
                    ActionId.of("action.item_swing:spear"),
                    ActionId.of("action.item_swing:trident"),
                    ActionId.of("action.item_swing:generic"),
                    ActionId.of("action.item_swing:empty"),
                    ActionId.of("action.lance_thrust"),
                    ActionId.of("action.lance_jab")));

    private static final Set<ActionId> BBMODEL_FOUR_EMOTES = Set.of(
            ActionId.of("action.wave"),
            ActionId.of("action.sit_emote"),
            ActionId.of("action.cheer"),
            ActionId.of("action.point"));

    private static final Set<ActionId> YSM_EXTRA_SLOTS = buildYsmExtraSlots();

    private static Set<ActionId> buildYsmExtraSlots() {
        Set<ActionId> slots = new LinkedHashSet<>();
        for (int i = 0; i < 26; i++) {
            slots.add(ActionId.of("action.emote_slot:" + i));
        }
        return Set.copyOf(slots);
    }

    @SafeVarargs
    private static Set<ActionId> union(Set<ActionId>... parts) {
        Set<ActionId> all = new LinkedHashSet<>();
        for (Set<ActionId> part : parts) {
            all.addAll(part);
        }
        return Set.copyOf(all);
    }

    @Test
    void expectedCapabilityMatricesMatchCatalogExactly() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();

        Set<ActionId> expectedYsm = union(LOCOMOTION_IDS, BODY_POSE_IDS, ITEM_IDS, YSM_EXTRA_SLOTS);
        Set<ActionId> expectedBbmodel = union(LOCOMOTION_IDS, BODY_POSE_IDS, ITEM_IDS, BBMODEL_FOUR_EMOTES);
        Set<ActionId> expectedFigura = LOCOMOTION_IDS;

        assertEquals(expectedYsm, catalog.requiredFor(ActionFormatKind.YSM), "YSM required matrix drifted");
        assertEquals(expectedBbmodel, catalog.requiredFor(ActionFormatKind.BBMODEL), "BBMODEL required matrix drifted");
        assertEquals(expectedFigura, catalog.requiredFor(ActionFormatKind.FIGURA), "FIGURA required matrix drifted");

        // Armor is YSM-only
        assertTrue(catalog.require(ActionId.of("action.armor:head")).supports(ActionFormatKind.YSM));
        assertFalse(catalog.require(ActionId.of("action.armor:head")).supports(ActionFormatKind.BBMODEL));
        assertFalse(catalog.require(ActionId.of("action.armor:head")).supports(ActionFormatKind.FIGURA));
    }

    @Test
    void ysmBinderResolvesEveryRequiredYsmActionWithModelAndLibrary() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        Set<String> thirdPersonClips = new LinkedHashSet<>();
        thirdPersonClips.add("idle");
        thirdPersonClips.add("walk");
        thirdPersonClips.add("hold_mainhand:sword");
        thirdPersonClips.add("hold_mainhand:lance#ground");
        for (int i = 0; i < 26; i++) {
            thirdPersonClips.add("extra" + i);
        }
        ModelClipInventory inventory = ModelClipInventory.of(
                thirdPersonClips,
                Set.of("idle", "hold_mainhand:sword", "swing_hand", "arm_sway"));
        ActionBindingTable bindings = YsmBinder.INSTANCE.bind(
                catalog,
                inventory,
                Map.of(ActionId.of("action.wave"), "extra1"),
                Map.of());
        ActionResolver resolver = new ActionResolver(catalog, defaultEngineLibrary());

        ActionAvailabilityReport report = resolver.inspect("ysm_sample", ActionFormatKind.YSM, bindings, ActionPerspective.THIRD_PERSON);
        assertTrue(report.allRequiredAvailable(), () -> "missing YSM required: " + report.missingRequired());

        assertEquals("extra1", resolver.resolveThirdPerson(ActionId.of("action.wave"), ActionFormatKind.YSM, bindings).clipName());
        assertEquals(ActionResolutionSource.MODEL, resolver.resolveThirdPerson(ActionId.of("action.item_hold:lance"), ActionFormatKind.YSM, bindings).source());
        assertEquals("hold_mainhand:lance#ground", resolver.resolveThirdPerson(ActionId.of("action.item_hold:lance"), ActionFormatKind.YSM, bindings).clipName());
        assertEquals("extra0", resolver.resolveThirdPerson(ActionId.of("action.emote_slot:0"), ActionFormatKind.YSM, bindings).clipName());
    }

    @Test
    void bbmodelBinderIgnoresYsmConventionsAndResolvesAllRequiredViaEngineLibraryAndVanilla() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        // Even if a bbmodel carries clips named "idle" or "hold_mainhand:sword", BbmodelBinder does NOT guess conventions.
        ModelClipInventory inventory = ModelClipInventory.of(Set.of("idle", "hold_mainhand:sword"), Set.of());
        ActionBindingTable bindings = BbmodelBinder.INSTANCE.bind(catalog, inventory);

        ActionResolver resolver = new ActionResolver(catalog, bbmodelEngineLibrary());
        ActionAvailabilityReport report = resolver.inspect("bbmodel_sample", ActionFormatKind.BBMODEL, bindings, ActionPerspective.THIRD_PERSON);
        assertTrue(report.allRequiredAvailable(), () -> "missing BBMODEL required: " + report.missingRequired());
        assertEquals(0, report.bySource(ActionResolutionSource.MODEL).size());

        for (ActionId emote : BBMODEL_FOUR_EMOTES) {
            ResolvedClipName resolved = resolver.resolveThirdPerson(emote, ActionFormatKind.BBMODEL, bindings);
            assertEquals(ActionResolutionSource.ENGINE_LIBRARY, resolved.source());
        }
        ResolvedClipName ysmOnly = resolver.resolveThirdPerson(ActionId.of("action.emote_slot:0"), ActionFormatKind.BBMODEL, bindings);
        assertEquals(ActionResolutionSource.UNAVAILABLE, ysmOnly.source());
    }

    @Test
    void figuraBinderNeverParticipatesInClipBindingAndFallsThroughLikeBbmodel() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        ModelClipInventory inventory = ModelClipInventory.of(Set.of("idle", "custom_wave"), Set.of("arm_sway"));
        ActionBindingTable bindings = FiguraBinder.INSTANCE.bind(
                catalog,
                inventory,
                Map.of(ActionId.of("action.wave"), "custom_wave"),
                Map.of(ActionId.of("action.first_person:arm_sway"), "arm_sway"));

        assertFalse(bindings.declared(ActionId.of("action.wave")));
        assertTrue(bindings.thirdPersonClips().isEmpty());
        assertTrue(bindings.firstPersonClips().isEmpty());

        ActionResolver resolver = new ActionResolver(catalog, EngineActionLibrary.empty());
        ActionAvailabilityReport report = resolver.inspect("figura_sample", ActionFormatKind.FIGURA, bindings, ActionPerspective.THIRD_PERSON);
        assertTrue(report.allRequiredAvailable(), () -> "missing FIGURA required: " + report.missingRequired());
        assertEquals(0, report.bySource(ActionResolutionSource.MODEL).size());

        ResolvedClipName idle = resolver.resolveThirdPerson(ActionId.of("action.idle"), ActionFormatKind.FIGURA, bindings);
        assertEquals(ActionResolutionSource.VANILLA_HUMANOID, idle.source());
        assertNull(idle.clipName());
    }

    private static EngineActionLibrary defaultEngineLibrary() {
        return EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.wave"), "builtin.wave")
                .thirdPerson(ActionId.of("action.idle"), "builtin.idle")
                .build();
    }

    private static EngineActionLibrary bbmodelEngineLibrary() {
        return EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.wave"), "extra0")
                .thirdPerson(ActionId.of("action.sit_emote"), "extra1")
                .thirdPerson(ActionId.of("action.cheer"), "extra2")
                .thirdPerson(ActionId.of("action.point"), "extra3")
                .thirdPerson(ActionId.of("action.idle"), "idle")
                .build();
    }
}
