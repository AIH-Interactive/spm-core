package dev.spm.core.format.figura;

import dev.spm.core.api.*;
import dev.spm.core.format.figura.FiguraAvatarRuntime.HostSnapshot;
import dev.spm.core.lua.LuaBudget;
import dev.spm.core.lua.LuaException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FiguraRuntimeExtensionsTest {

    private static byte[] buildZip(Map<String, String> entries) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (var e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private static String sampleBbmodel() {
        return """
                {
                  "meta": {"format_version": "4.5", "model_format": "free"},
                  "name": "avatar",
                  "resolution": {"width": 16, "height": 16},
                  "elements": [{"uuid": "e1", "name": "cube", "from": [-2,0,-2], "to": [2,4,2], "faces": {}}],
                  "outliner": [{"uuid": "g1", "name": "Head", "origin": [0, 0, 0], "children": ["e1"]}],
                  "animations": [{
                    "name": "nod",
                    "length": 1.0,
                    "loop": "loop",
                    "animators": {
                      "g1": {
                        "name": "Head",
                        "keyframes": [
                          {"channel": "rotation", "time": 0.0, "interpolation": "linear", "data_points": [{"x": 0, "y": 0, "z": 0}]},
                          {"channel": "rotation", "time": 1.0, "interpolation": "linear", "data_points": [{"x": 40, "y": 0, "z": 0}]},
                          {"channel": "position", "time": 0.0, "interpolation": "linear", "data_points": [{"x": 0, "y": 0, "z": 0}]},
                          {"channel": "position", "time": 1.0, "interpolation": "linear", "data_points": [{"x": 0, "y": 8, "z": 0}]}
                        ]
                      }
                    }
                  }]
                }
                """;
    }

    private static FiguraAvatarRuntime createRuntime(Map<String, String> files) throws Exception {
        byte[] zip = buildZip(files);
        var importer = new FiguraAssetImporter();
        var key = new ResourceKey("test-avatar.zip");
        var req = new ImportRequest(
                new ModelSource("test-avatar", key, k -> new ByteArrayInputStream(zip)),
                FormatHint.FIGURA, DecodePolicy.conservative(),
                new ResourceBudget(16L << 20), new CancellationToken());
        ImportResult imported = importer.importModel(req);
        HostSnapshot snap = HostSnapshot.builder()
                .playerName("Alex")
                .position(1.0, 2.0, 3.0)
                .fps(120f)
                .build();
        return FiguraAvatarRuntime.create(imported, LuaBudget.avatarDefault(new CancellationToken()), snap);
    }

    @Test
    void eventRemoveRemovesOnlyTargetedHandlerOrNameAndStandardEventsArePopulated() throws Exception {
        String script = """
                countA = 0
                countB = 0
                local function fnA() countA = countA + 1 end
                local function fnB() countB = countB + 1 end
                events.TICK:register(fnA, "tagA")
                events.TICK:register(fnB, "tagB")
                assert(#events.TICK == 2)
                assert(events.TICK:getRegisteredCount("tagA") == 1)
                local removed = events.TICK:remove(fnA)
                assert(removed == 1)
                assert(#events.TICK == 1)
                events.TICK:register(fnA, "named")
                assert(events.TICK:remove("named") == 1)
                assert(#events.TICK == 1)
                local all = events:getEvents()
                assert(all.POST_WORLD_RENDER ~= nil)
                assert(all.KEY_PRESS ~= nil)
                assert(all.DAMAGE ~= nil)
                assert(all.TOTEM ~= nil)
                """;
        var rt = createRuntime(Map.of(
                "avatar.json", "{\"name\":\"test\",\"autoScripts\":[\"script\"]}",
                "model.bbmodel", sampleBbmodel(),
                "script.lua", script));
        HostSnapshot snap = HostSnapshot.builder().playerName("Alex").build();
        rt.tick(snap);
        assertEquals(0.0, rt.vm().globals().rawGet("countA").asDouble(), 1e-9);
        assertEquals(1.0, rt.vm().globals().rawGet("countB").asDouble(), 1e-9);
    }

    @Test
    void hostSnapshotBuilderMatchesCanonicalConstructorAndToBuilder() {
        HostSnapshot built = HostSnapshot.builder()
                .position(1, 2, 3)
                .velocity(4, 5, 6)
                .rotation(10f, 20f, 30f)
                .health(18f, 20f)
                .crouching(true).sprinting(true).swimming(false).flying(true)
                .onGround(false).swingingArm(true)
                .playerName("Steve").playerUuid("uuid-1").isHost(false)
                .worldTime(123.5).rainGradient(0.5f).fps(144f)
                .mainHandItem("minecraft:diamond_sword").offHandItem("minecraft:shield")
                .build();
        HostSnapshot canonical = new HostSnapshot(
                1, 2, 3, 4, 5, 6, 10f, 20f, 30f, 18f, 20f,
                true, true, false, true, false, true,
                "Steve", "uuid-1", false, 123.5, 0.5f, 144f,
                "minecraft:diamond_sword", "minecraft:shield");
        assertEquals(canonical, built);
        assertEquals(canonical, built.toBuilder().build());
    }

    @Test
    void vectorsMatricesListFilesAnimationSampleAndCosmeticStateWorkEndToEnd() throws Exception {
        String script = """
                -- listFiles
                local rootFiles = listFiles("", false)
                local subFiles = listFiles("lib", true)
                assert(#rootFiles >= 1)
                assert(#subFiles == 2)

                -- vectors extensions
                local rgb = vectors.hsvToRGB(0, 1, 1)
                assert(math.abs(rgb.x - 1) < 1e-6 and math.abs(rgb.y) < 1e-6)
                local hsv = vectors.rgbToHSV(rgb)
                assert(math.abs(hsv.y - 1) < 1e-6 and math.abs(hsv.z - 1) < 1e-6)
                assert(vectors.rgbToHex(1, 0, 0.5) == "FF0080")
                local rot = vectors.rotateAroundAxis(90, vec(1, 0, 0), vec(0, 0, 1))
                assert(math.abs(rot.x) < 1e-6 and math.abs(rot.y - 1) < 1e-6)
                local dir = vectors.angleToDir(0, 0)
                assert(math.abs(dir.z - 1) < 1e-6)
                local v = vec(3, 4, 0):clamped(0, 2)
                assert(math.abs(v:length() - 2) < 1e-6)
                local a = vec(1.2, 2.7):floor():applyFunc(function(x) return x * 10 end)
                assert(a.x == 10 and a.y == 20)
                local aug = vec(1, 2, 3):augmented(1)
                assert(aug.w == 1)

                -- matrices extensions
                local m = matrices.compose4(vec(1, 2, 3), vec(0, 0, 90), vec(2, 2, 2))
                local pt = m:apply(vec(1, 0, 0))
                assert(math.abs(pt.x - 1) < 1e-6 and math.abs(pt.y - 4) < 1e-6 and math.abs(pt.z - 3) < 1e-6)
                local inv = m:inverted()
                local back = inv:apply(pt)
                assert(math.abs(back.x - 1) < 1e-5 and math.abs(back.y) < 1e-5)
                assert(math.abs(m:det() - 8) < 1e-6)
                local m3 = matrices.mat3()
                assert(m3:deaugmented():det() == 1)
                local e = matrices.composeEulerXYZ(0, 0, 90):applyDir(vec(1, 0, 0))
                assert(math.abs(e.y - 1) < 1e-6)
                local s4 = matrices.sample4({
                  { time = 0, pos = vec(0, 0, 0), rot = vec(0, 0, 0), scale = vec(1, 1, 1) },
                  { time = 1, pos = vec(10, 0, 0), rot = vec(0, 0, 0), scale = vec(1, 1, 1) }
                }, 0.5)
                assert(math.abs(s4:apply(vec(0, 0, 0)).x - 5) < 1e-6)

                -- Animation:sample (stateless)
                local anim = animations.model.nod
                assert(anim:getName() == "nod")
                assert(anim:isStopped())
                local sampled = anim:sample(models.model.Head, 0.5)
                assert(sampled.driven)
                assert(math.abs(sampled.rot.x - 20) < 1e-5)
                assert(math.abs(sampled.pos.y - 4) < 1e-5)
                assert(anim:getTime() == 0)
                assert(#animations:getAnimations() == 1)

                -- cosmetic_state
                cosmetic_state:set("mode", "glow")
                cosmetic_state:set("level", 3)
                cosmetic_state:set("enabled", true)
                assert(cosmetic_state:get("mode") == "glow")
                assert(cosmetic_state:get("level") == 3)
                assert(cosmetic_state:get("enabled") == true)
                assert(cosmetic_state:get("missing") == nil)
                local okNil = pcall(function() cosmetic_state:set("bad", nil) end)
                assert(not okNil)
                local okNan = pcall(function() cosmetic_state:set("bad", 0/0) end)
                assert(not okNan)
                """;
        var rt = createRuntime(Map.of(
                "avatar.json", "{\"name\":\"test\",\"autoScripts\":[\"main\"]}",
                "model.bbmodel", sampleBbmodel(),
                "main.lua", script,
                "lib/a.lua", "return 1",
                "lib/sub/b.lua", "return 2"));
        rt.initialize();
    }
}
