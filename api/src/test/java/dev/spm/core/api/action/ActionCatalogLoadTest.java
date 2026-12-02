package dev.spm.core.api.action;

import dev.spm.core.api.skeleton.BoneSemantic;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActionCatalogLoadTest {

    @Test
    void bundledCatalogIsCompactAndValid() throws IOException {
        try (InputStream in = ActionCatalog.class.getResourceAsStream(ActionCatalog.DEFAULT_RESOURCE)) {
            assertNotNull(in, "bundled actions.json must exist");
            byte[] bytes = in.readAllBytes();
            assertTrue(bytes.length < 40 * 1024, "actions.json must stay < 40 KB, got " + bytes.length);
        }

        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        assertTrue(catalog.size() >= 100);
        assertArrayEquals(
                new ActionChannel[] {
                        ActionChannel.LOCOMOTION,
                        ActionChannel.BODY_POSE,
                        ActionChannel.ITEM_HOLD,
                        ActionChannel.ITEM_USE,
                        ActionChannel.ITEM_SWING,
                        ActionChannel.EMOTE,
                        ActionChannel.ARMOR,
                        ActionChannel.PARALLEL,
                        ActionChannel.FIRST_PERSON,
                        ActionChannel.COMPAT
                },
                ActionChannel.values());
    }

    @Test
    void coversAllHostStatesRidingSlotsWeaponsAndCategories() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();

        // All 20 non-empty PlayerActionState values
        List<String> playerActionStates = List.of(
                "death", "riptide", "sleep", "swim", "climb", "climbing",
                "ladder_up", "ladder_stillness", "ladder_down", "fly", "elytra_fly",
                "swim_stand", "attacked", "jump", "sneak", "sneaking", "run", "walk", "idle", "ride");
        assertEquals(20, playerActionStates.size());
        for (String state : playerActionStates) {
            assertTrue(catalog.contains(ActionId.of("action." + state)), "missing PlayerActionState " + state);
        }

        // All 4 RidingAnimationPlan.Kind slots
        for (String ridingSlot : List.of("sit", "ride", "ride_pig", "boat")) {
            ActionDescriptor desc = catalog.require(ActionId.of("action." + ridingSlot));
            assertEquals(ActionChannel.BODY_POSE, desc.channel());
        }

        // All 5 WeaponKind values (TRIDENT, LANCE, SPEAR, MACE + NONE/generic) across hold/use/swing
        for (String weapon : List.of("trident", "lance", "spear", "mace", "generic")) {
            assertTrue(catalog.contains(ActionId.of("action.item_hold:" + weapon)), "missing hold:" + weapon);
            assertTrue(catalog.contains(ActionId.of("action.item_use:" + weapon)), "missing use:" + weapon);
            assertTrue(catalog.contains(ActionId.of("action.item_swing:" + weapon)), "missing swing:" + weapon);
        }

        // All item hold categories
        for (String cat : List.of(
                "sword", "axe", "pickaxe", "shovel", "hoe", "bow", "crossbow", "charged_crossbow",
                "shield", "trident", "spear", "lance", "mace", "fishing", "throwable_potion", "generic", "empty")) {
            assertEquals(ActionChannel.ITEM_HOLD, catalog.require(ActionId.of("action.item_hold:" + cat)).channel());
        }

        // All item use categories
        for (String cat : List.of(
                "eat", "drink", "bow", "crossbow", "spyglass", "block", "brush", "toot",
                "spear", "lance", "trident", "mace", "fishing", "generic")) {
            assertEquals(ActionChannel.ITEM_USE, catalog.require(ActionId.of("action.item_use:" + cat)).channel());
        }

        // All item swing categories
        for (String cat : List.of(
                "sword", "axe", "pickaxe", "shovel", "hoe", "mace", "lance",
                "spear", "trident", "generic", "empty")) {
            assertEquals(ActionChannel.ITEM_SWING, catalog.require(ActionId.of("action.item_swing:" + cat)).channel());
        }

        // All lance semantic slots
        for (String lanceSlot : List.of(
                "action.lance_hold", "action.lance_charge", "action.lance_thrust", "action.lance_jab",
                "action.lance_lunge", "action.lance_ride_hold", "action.lance_ride_charge",
                "action.lance_fall_flying_charge")) {
            assertTrue(catalog.contains(ActionId.of(lanceSlot)), "missing " + lanceSlot);
        }

        // Core emotes + parallel + armor + first_person + compat
        for (String id : List.of(
                "action.wave", "action.sit_emote", "action.cheer", "action.point", "action.clap", "action.emote_generic",
                "action.blink", "action.hair_sway", "action.breath",
                "action.armor:head", "action.armor:chest", "action.armor:legs", "action.armor:feet",
                "action.first_person:map_hold", "action.first_person:item_equip", "action.first_person:arm_sway",
                "action.compat.tac", "action.compat.parcool", "action.compat.slashblade",
                "action.compat.swem", "action.compat.tlm", "action.compat.im",
                "action.compat.iss", "action.compat.carryon")) {
            assertTrue(catalog.contains(ActionId.of(id)), "missing " + id);
        }
    }

    @Test
    void boneGroupTokensExpandProperly() {
        BoneTargets arms = BoneTargets.parse(List.of("ARMS", "RIGHT_ITEM"));
        assertTrue(arms.contains(BoneSemantic.LEFT_UPPER_ARM));
        assertTrue(arms.contains(BoneSemantic.RIGHT_HAND));
        assertTrue(arms.contains(BoneSemantic.RIGHT_ITEM));
        assertFalse(arms.contains(BoneSemantic.LEFT_UPPER_LEG));

        BoneTargets legs = BoneTargets.parse(List.of("LEGS"));
        assertTrue(legs.contains(BoneSemantic.LEFT_FOOT));
        assertFalse(legs.contains(BoneSemantic.HEAD));

        BoneTargets all = BoneTargets.parse(List.of("ALL"));
        assertTrue(all.isAll());
        assertEquals(Set.of(BoneSemantic.values()), all.bones());
    }

    @Test
    void strictValidationFailsFastOnMalformedOrInvalidCatalogs() {
        String valid = minimalCatalogJson();
        assertEquals(2, ActionCatalog.parse(valid).size());

        // Malformed JSON: leading zero, comment, trailing token, trailing comma, duplicate key
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"schemaVersion\": 1,", "\"schemaVersion\": 01,")));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse("// comment\n" + valid));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid + " {}"));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"actions\": [", "\"actions\": [ ,")));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"schema\": \"spm_core.action_catalog\",",
                "\"schema\": \"spm_core.action_catalog\", \"schema\": \"spm_core.action_catalog\",")));

        // BOM rejected on stream load
        byte[] bomBytes = ("\uFEFF" + valid).getBytes(StandardCharsets.UTF_8);
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.load(new ByteArrayInputStream(bomBytes)));

        // Unknown channel, bone, format, fallback target, duplicate ID, reordered ordinal
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"channel\": \"LOCOMOTION\"", "\"channel\": \"NOPE\"")));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"ALL\"", "\"WING\"")));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"requiredFor\": []", "\"requiredFor\": [\"GLTF\"]")));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"chain\": [\"action.idle\"]", "\"chain\": [\"action.missing\"]")));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"id\": \"action.walk\"", "\"id\": \"action.idle\"")));
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(valid.replace("\"ordinal\": 1", "\"ordinal\": 2")));

        // Fallback target on another channel rejected
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(
                valid.replace("\"channel\": \"LOCOMOTION\", \"fallbackGroup\": \"g\"", "\"channel\": \"EMOTE\", \"fallbackGroup\": \"g\"")));

        // requiredFor not subset of supports rejected
        assertThrows(ActionCatalogException.class, () -> ActionCatalog.parse(
                valid.replace("\"supports\": [\"YSM\"], \"requiredFor\": []", "\"supports\": [\"YSM\"], \"requiredFor\": [\"BBMODEL\"]")));
    }

    private static String minimalCatalogJson() {
        StringBuilder defaults = new StringBuilder();
        ActionChannel[] channels = ActionChannel.values();
        for (int i = 0; i < channels.length; i++) {
            defaults.append("\"").append(channels[i].name()).append("\": ")
                    .append("{\"priority\": 0, \"interrupt\": \"ALWAYS\", \"blendIn\": 2, \"blendOut\": 2, ")
                    .append("\"playMode\": \"LOOP\", \"firstPersonOnly\": false, \"additive\": false, ")
                    .append("\"bones\": [\"ALL\"], \"fallbackGroup\": null, \"supports\": [\"YSM\"], \"requiredFor\": []}");
            if (i + 1 < channels.length) {
                defaults.append(", ");
            }
        }
        return "{"
                + "\"schema\": \"spm_core.action_catalog\", "
                + "\"schemaVersion\": 1, "
                + "\"channelDefaults\": {" + defaults + "}, "
                + "\"fallbackGroups\": {\"g\": {\"chain\": [\"action.idle\"], \"vanilla\": true}}, "
                + "\"actions\": ["
                + "  {\"ordinal\": 0, \"id\": \"action.idle\", \"channel\": \"LOCOMOTION\"},"
                + "  {\"ordinal\": 1, \"id\": \"action.walk\", \"channel\": \"LOCOMOTION\", \"fallbackGroup\": \"g\"}"
                + "]"
                + "}";
    }
}
