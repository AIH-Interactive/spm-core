package dev.spm.core.format.figura;

import dev.spm.core.api.*;
import dev.spm.core.format.figura.FiguraAvatarRuntime.*;
import dev.spm.core.lua.LuaBudget;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class FiguraContractC40Test {

    private static ImportResult importZip(Map<String, String> files) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (var e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        byte[] zip = baos.toByteArray();
        return new FiguraAssetImporter().importModel(new ImportRequest(
                new ModelSource("c40-avatar", new ResourceKey("c40-avatar.zip"), k -> new ByteArrayInputStream(zip)),
                FormatHint.FIGURA, DecodePolicy.conservative(),
                new ResourceBudget(16L << 20), new CancellationToken()));
    }

    private static String bbmodel() {
        return """
                {
                  "meta": {"format_version": "4.5", "model_format": "free"},
                  "name": "avatar",
                  "resolution": {"width": 16, "height": 16},
                  "elements": [{"uuid": "e1", "name": "cube", "from": [-2,0,-2], "to": [2,4,2], "faces": {}}],
                  "outliner": [{"uuid": "g1", "name": "Head", "origin": [0, 0, 0], "children": ["e1"]}]
                }
                """;
    }

    @Test
    void enforcesPermissionsOnEffectsTasksWheelAndKeybinds_C40_7() throws Exception {
        String script = """
                assert(avatar:getPermissionLevel() == "DEFAULT")
                nameplate.ENTITY:setText("RemoteName")
                local t = models.model.Head:newText("badge"):setText("Hi")
                local kb = keybinds:newKeybind("wave", "key.keyboard.r")
                local page = action_wheel:newPage("main")
                page:newAction(1):title("Dance")
                action_wheel:setPage(page)
                function events.TICK()
                    for i = 1, 30 do
                        particles:newParticle("minecraft:heart", 0, 1, 0)
                        sounds:playSound("minecraft:entity.experience_orb.pickup", 0, 1, 0, 1.0, 1.0)
                    end
                end
                """;
        try (ImportResult imported = importZip(Map.of(
                "avatar.json", "{\"name\":\"remote\",\"autoScripts\":[\"script\"]}",
                "model.bbmodel", bbmodel(),
                "script.lua", script))) {
            HostSnapshot remoteSnap = HostSnapshot.builder().playerName("Guest").isHost(false).build();
            FiguraAvatarRuntime rt = FiguraAvatarRuntime.create(
                    imported, LuaBudget.avatarDefault(new CancellationToken()), remoteSnap);
            rt.tick(remoteSnap);
            FiguraFrame frame = rt.render(0f, remoteSnap);

            long particleCount = frame.effects().stream().filter(e -> e.asTyped() instanceof TypedEffect.Particle).count();
            long soundCount = frame.effects().stream().filter(e -> e.asTyped() instanceof TypedEffect.Sound).count();
            assertEquals(FiguraPermissions.remoteDefaults().maxParticlesPerTick(), particleCount);
            assertEquals(FiguraPermissions.remoteDefaults().maxSoundsPerTick(), soundCount);
            // Remote profile denies keybinds and action wheel while keeping nameplate + render tasks.
            assertTrue(frame.keybinds().isEmpty());
            assertTrue(frame.actionWheel().actions().isEmpty());
            assertEquals("RemoteName", frame.nameplates().get("ENTITY").text());
            assertTrue(frame.renderParts().containsKey("model.bbmodel/Head"));
        }
    }

    @Test
    void exposesRenderPartsTasksNameplateWheelAndKeybindIr_C40_8_And_C40_9() throws Exception {
        String script = """
                clicked = 0
                pressed = 0
                models.model.Head:setPrimaryRenderType("EMISSIVE"):setParentType("Head")
                models.model.Head:newItem("halo"):setItem("minecraft:nether_star"):setPos(0, 8, 0):setRot(10, 20, 30):setScale(0.5)
                nameplate.ENTITY:setText("HostTitle"):setOutline(true):setBackgroundColor(1, 0, 0, 0.5)
                local page = action_wheel:newPage("Emotes")
                local act = page:newAction(1):title("Wave"):item("minecraft:feather"):color(0.2, 0.6, 1.0)
                act:onToggle(function(state) clicked = state and 1 or 0 end)
                action_wheel:setPage(page)
                local kb = keybinds:newKeybind("toggle", "key.keyboard.g", true)
                kb:onPress(function() pressed = pressed + 1 end)
                function events.TICK()
                    sounds:playSound("minecraft:block.note_block.harp", 1, 2, 3, 0.8, 1.2)
                end
                """;
        try (ImportResult imported = importZip(Map.of(
                "avatar.json", "{\"name\":\"host\",\"autoScripts\":[\"script\"]}",
                "model.bbmodel", bbmodel(),
                "script.lua", script))) {
            HostSnapshot hostSnap = HostSnapshot.builder().playerName("Host").isHost(true).build();
            FiguraAvatarRuntime rt = FiguraAvatarRuntime.create(
                    imported, LuaBudget.avatarDefault(new CancellationToken()), hostSnap);
            rt.tick(hostSnap);
            rt.pressKey("key.keyboard.g");
            assertTrue(rt.triggerWheelAction(1, false));
            FiguraFrame frame = rt.render(0f, hostSnap);

            assertEquals(1.0, rt.vm().globals().rawGet("pressed").asDouble(), 1e-9);
            assertEquals(1.0, rt.vm().globals().rawGet("clicked").asDouble(), 1e-9);

            RenderPartState head = frame.renderParts().get("model.bbmodel/Head");
            assertNotNull(head);
            assertEquals("EMISSIVE", head.primaryRenderType());
            assertEquals("Head", head.parentType());
            assertEquals(1, head.tasks().size());
            assertEquals("ITEM", head.tasks().get(0).kind());
            assertEquals("minecraft:nether_star", head.tasks().get(0).payload());

            NameplateState np = frame.nameplates().get("ENTITY");
            assertNotNull(np);
            assertEquals("HostTitle", np.text());
            assertTrue(np.outline());

            assertEquals("Emotes", frame.actionWheel().currentPageTitle());
            assertEquals(1, frame.actionWheel().actions().size());
            assertTrue(frame.actionWheel().actions().get(0).toggled());

            assertEquals(1, frame.keybinds().size());
            assertEquals("key.keyboard.g", frame.keybinds().get(0).keyName());
            assertTrue(frame.keybinds().get(0).pressed());

            var sound = frame.effects().stream()
                    .map(EffectCommand::asTyped)
                    .filter(t -> t instanceof TypedEffect.Sound)
                    .map(t -> (TypedEffect.Sound) t)
                    .findFirst().orElseThrow();
            assertEquals("minecraft:block.note_block.harp", sound.id());
            assertEquals(0.8f, sound.volume(), 1e-4f);
            assertEquals(1.2f, sound.pitch(), 1e-4f);
        }
    }
}
