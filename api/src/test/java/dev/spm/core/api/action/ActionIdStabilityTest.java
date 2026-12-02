package dev.spm.core.api.action;

import dev.spm.core.action.wire.ActionStateWire;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Snapshot gate (§4.1):
 * locks every action ID string and its contiguous ordinal 0..N-1.
 * New actions may only be appended at the end.
 */
class ActionIdStabilityTest {

    private static final List<String> SNAPSHOT_1_3_8 = List.of(
            "action.idle",
            "action.walk",
            "action.run",
            "action.jump",
            "action.fly",
            "action.elytra_fly",
            "action.swim",
            "action.swim_stand",
            "action.sneak",
            "action.sneaking",
            "action.climb",
            "action.climbing",
            "action.ladder_up",
            "action.ladder_stillness",
            "action.ladder_down",
            "action.death",
            "action.riptide",
            "action.sleep",
            "action.attacked",
            "action.sit",
            "action.ride",
            "action.ride_pig",
            "action.boat",
            "action.item_hold:sword",
            "action.item_hold:axe",
            "action.item_hold:pickaxe",
            "action.item_hold:shovel",
            "action.item_hold:hoe",
            "action.item_hold:bow",
            "action.item_hold:crossbow",
            "action.item_hold:charged_crossbow",
            "action.item_hold:shield",
            "action.item_hold:trident",
            "action.item_hold:spear",
            "action.item_hold:lance",
            "action.item_hold:mace",
            "action.item_hold:fishing",
            "action.item_hold:throwable_potion",
            "action.item_hold:generic",
            "action.item_hold:empty",
            "action.item_use:eat",
            "action.item_use:drink",
            "action.item_use:bow",
            "action.item_use:crossbow",
            "action.item_use:spyglass",
            "action.item_use:block",
            "action.item_use:brush",
            "action.item_use:toot",
            "action.item_use:spear",
            "action.item_use:lance",
            "action.item_use:trident",
            "action.item_use:mace",
            "action.item_use:fishing",
            "action.item_use:generic",
            "action.item_swing:sword",
            "action.item_swing:axe",
            "action.item_swing:pickaxe",
            "action.item_swing:shovel",
            "action.item_swing:hoe",
            "action.item_swing:mace",
            "action.item_swing:lance",
            "action.item_swing:spear",
            "action.item_swing:trident",
            "action.item_swing:generic",
            "action.item_swing:empty",
            "action.lance_hold",
            "action.lance_charge",
            "action.lance_thrust",
            "action.lance_jab",
            "action.lance_lunge",
            "action.lance_ride_hold",
            "action.lance_ride_charge",
            "action.lance_fall_flying_charge",
            "action.wave",
            "action.sit_emote",
            "action.cheer",
            "action.point",
            "action.clap",
            "action.emote_generic",
            "action.emote_slot:0",
            "action.emote_slot:1",
            "action.emote_slot:2",
            "action.emote_slot:3",
            "action.emote_slot:4",
            "action.emote_slot:5",
            "action.emote_slot:6",
            "action.emote_slot:7",
            "action.emote_slot:8",
            "action.emote_slot:9",
            "action.emote_slot:10",
            "action.emote_slot:11",
            "action.emote_slot:12",
            "action.emote_slot:13",
            "action.emote_slot:14",
            "action.emote_slot:15",
            "action.emote_slot:16",
            "action.emote_slot:17",
            "action.emote_slot:18",
            "action.emote_slot:19",
            "action.emote_slot:20",
            "action.emote_slot:21",
            "action.emote_slot:22",
            "action.emote_slot:23",
            "action.emote_slot:24",
            "action.emote_slot:25",
            "action.armor:head",
            "action.armor:chest",
            "action.armor:legs",
            "action.armor:feet",
            "action.blink",
            "action.hair_sway",
            "action.breath",
            "action.parallel_slot:0",
            "action.parallel_slot:1",
            "action.parallel_slot:2",
            "action.parallel_slot:3",
            "action.parallel_slot:4",
            "action.parallel_slot:5",
            "action.parallel_slot:6",
            "action.parallel_slot:7",
            "action.pre_parallel_slot:0",
            "action.pre_parallel_slot:1",
            "action.pre_parallel_slot:2",
            "action.pre_parallel_slot:3",
            "action.pre_parallel_slot:4",
            "action.pre_parallel_slot:5",
            "action.pre_parallel_slot:6",
            "action.pre_parallel_slot:7",
            "action.first_person:map_hold",
            "action.first_person:item_equip",
            "action.first_person:arm_sway",
            "action.compat.tac",
            "action.compat.parcool",
            "action.compat.slashblade",
            "action.compat.swem",
            "action.compat.tlm",
            "action.compat.im",
            "action.compat.iss",
            "action.compat.carryon");

    @Test
    void ordinalsAreContiguousAndMatchAppendOnlyBaseline() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        assertEquals(SNAPSHOT_1_3_8.size(), catalog.size());
        for (int i = 0; i < catalog.size(); i++) {
            ActionDescriptor descriptor = catalog.descriptors().get(i);
            assertEquals(i, descriptor.ordinal());
            assertEquals(i, catalog.ordinal(descriptor.id()));
            assertEquals(descriptor, catalog.byOrdinal(i).orElseThrow());
            assertEquals(SNAPSHOT_1_3_8.get(i), descriptor.id().key());
        }
        assertTrue(catalog.byOrdinal(-1).isEmpty());
        assertTrue(catalog.byOrdinal(catalog.size()).isEmpty());

        ActionStateWire.validateAppendOnly(SNAPSHOT_1_3_8, catalog);

        List<String> extended = new ArrayList<>(SNAPSHOT_1_3_8);
        extended.add("action.future_pose");
        ActionStateWire.validateAppendOnly(SNAPSHOT_1_3_8, extended);
    }

    @Test
    void rejectsRenamedReorderedOrShrunkCatalogs() {
        List<String> renamed = new ArrayList<>(SNAPSHOT_1_3_8);
        renamed.set(0, "action.idle_v2");
        assertThrows(IllegalStateException.class, () -> ActionStateWire.validateAppendOnly(SNAPSHOT_1_3_8, renamed));

        List<String> swapped = new ArrayList<>(SNAPSHOT_1_3_8);
        String first = swapped.get(0);
        swapped.set(0, swapped.get(1));
        swapped.set(1, first);
        assertThrows(IllegalStateException.class, () -> ActionStateWire.validateAppendOnly(SNAPSHOT_1_3_8, swapped));

        List<String> shrunk = new ArrayList<>(SNAPSHOT_1_3_8.subList(0, SNAPSHOT_1_3_8.size() - 1));
        assertThrows(IllegalStateException.class, () -> ActionStateWire.validateAppendOnly(SNAPSHOT_1_3_8, shrunk));
    }
}
