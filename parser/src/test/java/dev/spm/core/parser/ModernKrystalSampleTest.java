package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Exercises the real Modern sample shipped with the workspace when it is available. It carries
 * hundreds of cubes, render effects and a decoded ANIMATION_NEW block, so it catches authored-pose
 * and animation problems that synthetic one-cube fixtures cannot.
 */
class ModernKrystalSampleTest {
    private static final int[] diagChangedRotByTrigger = new int[128];
    private static Path sample() {
        for (String relative : new String[]{"../TestModel/KrystalV1.01.cpmmodel", "../../TestModel/KrystalV1.01.cpmmodel"}) {
            Path p = Path.of(relative);
            if (Files.isRegularFile(p)) return p.toAbsolutePath().normalize();
        }
        return null;
    }

    @Test void realKrystalModelConstructsAndSamplesWithoutFailure() throws Exception {
        Path path = sample();
        assumeTrue(path != null, "workspace TestModel/KrystalV1.01.cpmmodel not present");
        byte[] bytes = Files.readAllBytes(path);
        var budget = new ResourceBudget(512L << 20);
        var source = new ModelSource("file", new ResourceKey(path.getFileName().toString()),
                key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            var doc = asset.document();
            assertEquals("cpm-modern", doc.sourceFormat());
            assertTrue(doc.skeleton().boneCount() > 100, "real sample has hundreds of bones");
            assertFalse(doc.meshes().isEmpty());
            var animations = doc.metadata().get("animations");
            assertTrue(animations instanceof JsonObject, "Krystal carries decoded animation metadata");
            var registry = (JsonObject) animations;
            var animList = ((JsonArray) registry.get("animations")).values();
            assertFalse(animList.isEmpty(), "Krystal has at least one animation");
            var triggerList = ((JsonArray) registry.get("triggers")).values();
            assertFalse(triggerList.isEmpty());
            try (var session = new ModernSession(asset, budget)) {
                assertEquals(doc.skeleton().boneCount(), session.boneCount());
                var standing = session.sample(0, 0, Map.of(), token).pose();
                var bind = doc.bindPose();
                int changedRot = 0, changedPos = 0, changedCol = 0, changedScale = 0, changedHidden = 0, changedGlow = 0;
                for (int i = 0; i < doc.skeleton().boneCount(); i++) {
                    for (int a = 0; a < 3; a++) {
                        if (standing.rotationAt(i, a) != bind.rotationAt(i, a)) changedRot++;
                        if (standing.translationAt(i, a) != bind.translationAt(i, a)) changedPos++;
                        if (standing.scaleAt(i, a) != bind.scaleAt(i, a)) changedScale++;
                    }
                    if (standing.colorAt(i) != bind.colorAt(i)) changedCol++;
                    if (standing.hiddenAt(i) != bind.hiddenAt(i)) changedHidden++;
                    if (standing.glowAt(i) != bind.glowAt(i)) changedGlow++;
                }
                System.out.println("KR changed rot=" + changedRot + " pos=" + changedPos + " scale=" + changedScale
                        + " col=" + changedCol + " hidden=" + changedHidden + " glow=" + changedGlow);
                System.out.println("KR animCount=" + animList.size() + " triggerCount=" + triggerList.size()
                        + " staged=" + registry.get("staged") + " params=" + registry.get("parameters"));
                var byKindType = new TreeMap<String,Integer>();
                for (var rawTrigger : triggerList) {
                    var t = (JsonObject) rawTrigger;
                    String key = ((JsonString) t.get("kind")).value() + "/" + ((JsonString) t.get("animationType")).value();
                    byKindType.merge(key, 1, Integer::sum);
                }
                System.out.println("KR kinds=" + byKindType);
                for (var rawAnim : animList) {
                    var a = (JsonObject) rawAnim;
                    if (a.get("trigger") instanceof JsonNumber n) {
                        int tr = (int) n.value();
                        System.out.println("KR anim trigger=" + tr + " duration=" + a.get("duration")
                                + " priority=" + a.get("priority") + " additive=" + a.get("additive")
                                + " channels=" + ((JsonArray) a.get("channels")).values().size());
                    }
                }
                // Every sampled frame is committed as a complete finite pose and repeated sampling is stable.
                java.util.Arrays.fill(diagChangedRotByTrigger, 0);
                for (int tick = 1; tick < 25; tick += 3) {
                    var first = session.sample(tick, 0.25, Map.of(), token).pose();
                    var second = session.sample(tick, 0.25, Map.of(), token).pose();
                    assertEquals(doc.skeleton().boneCount(), first.boneCount());
                    assertArrayEquals(first.rotations(), second.rotations(), 0f, "same tick/inputs is deterministic");
                    assertArrayEquals(first.translations(), second.translations(), 0f);
                    assertArrayEquals(first.scales(), second.scales(), 0f);
                    assertArrayEquals(first.ownHidden(), second.ownHidden());
                }
                boolean anyGlow = false, anyHidden = false;
                for (int i = 0; i < doc.skeleton().boneCount(); i++) {
                    anyGlow |= doc.bindPose().glowAt(i) == 15;
                    anyHidden |= doc.bindPose().ownHidden()[i];
                }
                assertTrue(anyGlow || anyHidden, "Krystal carries GLOW/HIDE render effects");
            }
        }
        assertEquals(0, budget.used(), "session and import credits are fully released");
    }
}
