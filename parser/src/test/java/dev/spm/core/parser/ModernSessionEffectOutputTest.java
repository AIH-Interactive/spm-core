package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernEffectPlan;
import dev.spm.core.format.cpm.ModernEffectPlan.*;
import dev.spm.core.format.cpm.ModernRootPlan;
import dev.spm.core.runtime.ModernEffectOutput;
import dev.spm.core.runtime.ModernSession;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ModernSession's model-level render-effect output: the binary import must reach a session
 * through {@link ModernEffectPlan}, be readable from {@link ModernSession#effects()} and
 * {@link ModernSession#effectPlan()}, and never change the committed {@code Frame.pose()}.
 */
class ModernSessionEffectOutputTest {
    private static final double ANGLE = 2 * Math.PI / 65535.0;

    // ---------- synthetic .cpmmodel encoder (same framing as ModernEffectPlanTest) ----------

    private static byte[] framed(byte[] data) throws IOException {
        int sum = 0;
        for (byte b : data) sum += b & 255;
        var out = new ByteArrayOutputStream();
        out.write(83); out.write(data); out.write(sum >> 8); out.write(sum);
        return out.toByteArray();
    }
    private static void varint(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7f) != 0) { out.write((value & 0x7f) | 0x80); value >>>= 7; }
        out.write(value);
    }
    private static void svarint(ByteArrayOutputStream out, int value) {
        boolean negative = value < 0;
        long magnitude = Math.abs((long) value);
        int first = (int) (magnitude & 0x3f);
        if (negative) first |= 0x40;
        magnitude >>>= 6;
        if (magnitude != 0) {
            out.write(first | 0x80);
            while (magnitude > 0) {
                int b = (int) (magnitude & 0x7f);
                magnitude >>>= 7;
                out.write(magnitude != 0 ? b | 0x80 : b);
            }
        } else out.write(first);
    }
    private static void i16(ByteArrayOutputStream out, int value) {
        out.write((value >> 8) & 255); out.write(value & 255);
    }
    private static void vec(ByteArrayOutputStream out, int x, int y, int z) {
        i16(out, x); i16(out, y); i16(out, z);
    }
    private static void block(ByteArrayOutputStream out, int tag, byte[] body) throws IOException {
        out.write(tag); varint(out, body.length); out.write(body);
    }
    /** Returns a block body pre-filled with the effect ordinal. */
    private static ByteArrayOutputStream fx(int ordinal) {
        var body = new ByteArrayOutputStream();
        body.write(ordinal);
        return body;
    }
    private static void addBlock(ByteArrayOutputStream main, ByteArrayOutputStream body) throws IOException {
        block(main, 8, body.toByteArray());
    }

    /** One head-parented V2 cube with a mesh (as ModernEffectsTest), so bones head + cube/0 exist. */
    private static void meshCube(ByteArrayOutputStream main) throws IOException {
        main.write(21); main.write(24);
        main.write(new byte[]{1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0});
    }

    /** Wraps main blocks into the outer framed .cpmmodel. */
    private static byte[] wrap(byte[] mainBlocks) throws IOException {
        byte[] payload = framed(mainBlocks);
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    /** MODEL_SCALE, SCALING x2, PLAYER_SCALE, ITEM x3, FIRST_PERSON_HAND, flags, markers, GLOW/HIDE/COLOR. */
    private static byte[] fullModel() throws IOException {
        var main = new ByteArrayOutputStream();
        meshCube(main);
        block(main, 22, new byte[]{1, 0});                 // ROOT_INFO: PLAYER HEAD, hidden

        var b = fx(0); varint(b, 10); addBlock(main, b);   // GLOW cube 10
        b = fx(3); varint(b, 10); b.write(0x12); b.write(0x34); b.write(0x56); addBlock(main, b); // COLOR 0x123456
        b = fx(2); varint(b, 10); addBlock(main, b);       // HIDE cube 10

        // MODEL_SCALE: pos px (1,2,4), rotation raw (16383,0,32767), scale (1,1,3).
        b = fx(12);
        vec(b, 682, 1364, 2728); vec(b, 16383, 0, 32767); vec(b, 682, 682, 2046);
        addBlock(main, b);
        // SCALING #1: ENTITY 1.0, THIRD_PERSON 0.5, SAFE_FALL_DISTANCE 2.0.
        b = fx(13); b.write(0); i16(b, 682); b.write(4); i16(b, 341); b.write(24); i16(b, 1364);
        addBlock(main, b);
        // SCALING #2 replaces the map: option 255 (unknown ordinal kept) 0.5 only.
        b = fx(13); b.write(255); i16(b, 341);
        addBlock(main, b);
        // PLAYER_SCALE: 1.65, 1.20, 1.80.
        b = fx(11); i16(b, 165); i16(b, 120); i16(b, 180);
        addBlock(main, b);
        // ITEM cube 17 slot 2 (HEAD) with signed slotId -1; then two declarations for cube 17;
        // slot 5 RIGHT_SHOULDER with slotId 4 is the last and therefore effective.
        b = fx(7); varint(b, 17); b.write(2); b.write(255); addBlock(main, b);
        b = fx(7); varint(b, 17); b.write(5); b.write(4); addBlock(main, b);
        // ITEM cube 18 slot 0 LEFT_HAND slotId -128 (signed byte boundary).
        b = fx(7); varint(b, 18); b.write(0); b.write(128); addBlock(main, b);
        // FIRST_PERSON_HAND: left pos (682,0,-341) rot (0,16383,0) scale (682,1364,682);
        // right pos (0,682,0) rot (0,0,32767) scale (682,682,682).
        b = fx(15);
        vec(b, 682, 0, -341); vec(b, 0, 16383, 0); vec(b, 682, 1364, 682);
        vec(b, 0, 682, 0); vec(b, 0, 0, 32767); vec(b, 682, 682, 682);
        addBlock(main, b);
        b = fx(8); b.write(1); addBlock(main, b);          // HIDE_SKULL true
        b = fx(9); b.write(1); addBlock(main, b);          // REMOVE_ARMOR_OFFSET true
        addBlock(main, fx(17));                            // REMOVE_BED_OFFSET marker
        addBlock(main, fx(18));                            // INVIS_GLOW marker
        // Unknown ordinal 19: codec keeps it as UNKNOWN_19 with no payload.
        addBlock(main, fx(19));

        main.write(0); main.write(0);
        return wrap(main.toByteArray());
    }

    /** A model without any renderEffects block. */
    private static byte[] noEffectsModel() throws IOException {
        var main = new ByteArrayOutputStream();
        meshCube(main);
        main.write(0); main.write(0);
        return wrap(main.toByteArray());
    }

    private static ImportResult importModel(byte[] bytes, ResourceBudget budget, String name) throws Exception {
        var source = new ModelSource("binary", new ResourceKey(name), key -> new ByteArrayInputStream(bytes));
        var token = new CancellationToken();
        return new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token));
    }

    private static ModelAsset assetOf(ModelDocument doc) {
        return new ModelAsset(doc, List.of());
    }

    private static Skeleton skeleton(String... names) {
        int[] parents = new int[names.length];
        Arrays.fill(parents, -1);
        return new Skeleton(List.of(names), parents, new float[names.length * 3]);
    }

    private static JsonValue jsonString(String value) { return new JsonString(value); }

    // ---------- tests ----------

    @Test void modelLevelEffectsReachTheSessionThroughTheBinaryImport() throws Exception {
        var budget = new ResourceBudget(16 << 20);
        var token = new CancellationToken();
        try (var result = importModel(fullModel(), budget, "effect-output.cpmmodel")) {
            var asset = result.models().get(0).asset();
            var doc = asset.document();
            assertEquals("cpm-modern", doc.sourceFormat());
            int bone = doc.skeleton().names().indexOf("cube/0");
            assertTrue(bone >= 0, "mesh cube bone present: " + doc.skeleton().names());

            // The strict plan parses this real-shaped fixture: engine selection, not only JSON.
            var expected = ModernEffectPlan.parse(doc);
            try (var session = new ModernSession(asset, budget)) {
                // Output is already committed from construction, before any sample.
                assertEquals(expected, session.effectPlan(), "session parses the same plan as the strict parser");
                assertNotSame(expected, session.effectPlan(), "session owns its own parsed plan");
                var out = session.effects();
                assertSame(session.effectPlan(), out.plan(), "output exposes the complete immutable plan");

                // MODEL_SCALE: whole-player render scale, separate from per-cube SCALE.
                var modelScale = out.modelScale().orElseThrow();
                assertEquals(expected.modelScales().get(0), modelScale);
                assertEquals(1, out.modelScales().size());
                // Codec units: i16 / 682.0 for pos and scale, i16 * 2*PI/65535 for rotation.
                assertEquals(682.0 / 682.0, modelScale.pos().x(), 1e-15);
                assertEquals(1364.0 / 682.0, modelScale.pos().y(), 1e-15);
                assertEquals(2728.0 / 682.0, modelScale.pos().z(), 1e-15);
                assertEquals(16383 * ANGLE, modelScale.rotation().x(), 1e-15);
                assertEquals(0.0, modelScale.rotation().y(), 0.0);
                assertEquals(32767 * ANGLE, modelScale.rotation().z(), 1e-15);
                assertEquals(1.0, modelScale.scale().x(), 1e-15);
                assertEquals(1.0, modelScale.scale().y(), 1e-15);
                assertEquals(2046.0 / 682.0, modelScale.scale().z(), 1e-15);
                assertEquals(3.0, modelScale.scale().z(), 1e-15);
                assertTrue(out.scales().isEmpty(), "MODEL_SCALE is never folded into legacy per-cube SCALE");

                // SCALING: the plural/flat views delegate to the plan; the last declaration is the map a host installs last.
                assertEquals(List.of(
                        new ScalingOption(0, 1.0),
                        new ScalingOption(4, 0.5),
                        new ScalingOption(24, 2.0),
                        new ScalingOption(255, 341 / 682.0)), out.scalingOptions());
                assertEquals(out.scalingOptions(), expected.scalingOptions());
                assertEquals(List.of(new ScalingOption(255, 341 / 682.0)), out.activeScalingOptions());
                var lastScaling = out.scaling().orElseThrow();
                assertEquals(List.copyOf(lastScaling.options()), out.activeScalingOptions());
                assertEquals(2, out.scalings().size());
                assertEquals(4, out.scalingOptions().size(), "flattened plan view keeps both declarations");
                assertEquals(255, out.scalingOptions().get(3).option());
                assertEquals("UNKNOWN_255", ModernEffectPlan.scalingOptionName(255));

                // PLAYER_SCALE: deprecated body scale triple kept separate.
                var playerScale = out.playerScale().orElseThrow();
                assertEquals(expected.playerScales().get(0), playerScale);
                assertEquals(1.65, playerScale.eyeHeight(), 1e-15);
                assertEquals(1.2, playerScale.hitboxWidth(), 1e-15);
                assertEquals(1.8, playerScale.hitboxHeight(), 1e-15);
                assertEquals(1, out.playerScales().size());

                // ITEM: raw slot ordinal, signed slotId, last declaration per cube wins.
                assertEquals(3, out.itemRenderers().size());
                assertEquals(expected.itemRenderers(), out.itemRenderers());
                assertEquals(new ItemRenderer(17, 5, 4), out.itemRenderer(17).orElseThrow());
                assertEquals(new ItemRenderer(18, 0, Byte.MIN_VALUE), out.itemRenderer(18).orElseThrow());
                assertEquals(0, out.itemRenderer(18).orElseThrow().slot(), "LEFT_HAND ordinal");
                assertTrue(out.itemRenderer(10).isEmpty(), "cube without ITEM declaration has no renderer");
                assertTrue(out.itemRenderer(19).isEmpty());

                // FIRST_PERSON_HAND: both hands with codec units (px, rad, px-scale).
                var hands = out.firstPersonHand().orElseThrow();
                assertEquals(expected.firstPersonHands().get(0), hands);
                assertEquals(new PartTransform(
                        new Vec3(682 / 682.0, 0.0, -341 / 682.0),
                        new Vec3(0.0, 16383 * ANGLE, 0.0),
                        new Vec3(682 / 682.0, 1364 / 682.0, 682 / 682.0)), hands.left());
                assertEquals(new PartTransform(
                        new Vec3(0.0, 682 / 682.0, 0.0),
                        new Vec3(0.0, 0.0, 32767 * ANGLE),
                        new Vec3(682 / 682.0, 682 / 682.0, 682 / 682.0)), hands.right());
                assertEquals(1, out.firstPersonHands().size());

                // Boolean flags, markers, and root bindings are delegated unchanged.
                assertTrue(out.hideSkull());
                assertTrue(out.removeArmorOffset());
                assertTrue(out.removeBedOffset());
                assertTrue(out.invisGlow());
                assertEquals(expected.rootPlan(), out.rootPlan());
                assertSame(out.rootPlan(), out.roots(), "roots() is an alias of the session's own root plan");
                assertEquals(1, out.rootPlan().size());
                var root = out.rootPlan().resolvedRoots().get(0);
                assertEquals(ModernRootPlan.PLAYER, root.binding().rootClass());
                assertEquals("HEAD", root.binding().root());
                assertTrue(root.binding().hidden());
                assertEquals(doc.skeleton().names().indexOf("head"), root.boneIndex());

                // Declaration order incl. unknown effects, and the plan-backed sugar.
                assertEquals(expected.effects(), out.effects());
                assertEquals(expected.size(), out.size());
                assertFalse(out.isEmpty());
                assertEquals(16, out.size());
                assertEquals(List.of(new UnknownEffect("UNKNOWN_19")), out.unknown());
                assertEquals(expected.colors(), out.colors());
                assertEquals(expected.hides(), out.hides());
                assertEquals(expected.glows(), out.glows());
                assertEquals(expected.copyRules(), out.copyRules());
                assertTrue(out.perFaceUv().isEmpty(), "this fixture declares no PER_FACE_UV");
                assertTrue(out.copyRules().isEmpty(), "COPY_TRANSFORM rules are covered by ModernCopyTransformTest");

                // Every successful sample republishes the same immutable snapshot; the pose keeps
                // its authored GLOW/HIDE/COLOR and is not altered by the model-level declarations.
                var first = session.sample(0, 0, Map.of(), token);
                assertSame(out.plan(), session.effectPlan(), "snapshot survives sampling");
                assertSame(out, session.effects());
                var pose = first.pose();
                assertEquals(15, pose.glowAt(bone));
                assertTrue(pose.ownHidden()[bone]);
                assertEquals(0xff563412, pose.colorAt(bone), "RGB 0x123456 as 0xAABBGGRR");
                assertEquals(1f, pose.scaleAt(bone, 0), 0.0, "MODEL_SCALE does not rewrite the bone pose scale");
                assertEquals(0f, pose.rotationAt(bone, 0), 0.0);
                assertEquals(1f, pose.scaleAt(bone, 1), 0.0);
                assertEquals(doc.skeleton().boneCount(), pose.boneCount());

                var second = session.sample(1, 0.5, Map.of(), token);
                var again = second.pose();
                assertArrayEquals(pose.rotations(), again.rotations(), 0f);
                assertArrayEquals(pose.translations(), again.translations(), 0f);
                assertArrayEquals(pose.scales(), again.scales(), 0f);
                assertArrayEquals(pose.ownHidden(), again.ownHidden());
                assertArrayEquals(pose.colorsRgba(), again.colorsRgba());
                assertEquals(out, session.effects());

                // A rejected sample (non-monotonic tick) keeps the previous committed snapshot.
                assertThrows(IllegalArgumentException.class, () -> session.sample(0, 0, Map.of(), token));
                assertSame(out, session.effects());

                // Immutability: public lists cannot be modified.
                assertThrows(UnsupportedOperationException.class, () -> out.itemRenderers().clear());
                assertThrows(UnsupportedOperationException.class, () -> out.scalingOptions().clear());
                assertThrows(UnsupportedOperationException.class, () -> out.modelScales().clear());
                assertThrows(UnsupportedOperationException.class, () -> out.plan().effects().clear());

            }
            // Closed session releases its lease and rejects further effect queries; close is idempotent.
            var closed = new ModernSession(asset, budget);
            closed.close();
            assertThrows(IllegalStateException.class, closed::effects);
            assertThrows(IllegalStateException.class, closed::effectPlan);
            closed.close();
        }
        // Import resources are released only when the ImportResult and every session close.
        assertEquals(0, budget.used());
    }

    @Test void modelWithoutRenderEffectsYieldsAnEmptyOutputAndKeepsTheBindPose() throws Exception {
        var budget = new ResourceBudget(16 << 20);
        var token = new CancellationToken();
        try (var result = importModel(noEffectsModel(), budget, "no-effects.cpmmodel")) {
            var asset = result.models().get(0).asset();
            var doc = asset.document();
            // The binary codec emits an explicit empty effects holder when no block 8 is present.
            var holder = assertInstanceOf(JsonObject.class, doc.metadata().get("renderEffects"));
            assertTrue(assertInstanceOf(JsonArray.class, holder.get("effects")).values().isEmpty());
            try (var session = new ModernSession(asset, budget)) {
                var out = session.effects();
                assertNotNull(out);
                assertTrue(out.isEmpty());
                assertEquals(0, out.size());
                assertEquals(ModernEffectOutput.empty(), out, "value-equal to the shared empty output");
                assertEquals(ModernEffectPlan.parse(doc), out.plan());
                assertTrue(out.effects().isEmpty());
                assertTrue(out.modelScales().isEmpty());
                assertTrue(out.modelScale().isEmpty());
                assertTrue(out.playerScales().isEmpty());
                assertTrue(out.playerScale().isEmpty());
                assertTrue(out.itemRenderers().isEmpty());
                assertTrue(out.itemRenderer(10).isEmpty());
                assertTrue(out.firstPersonHands().isEmpty());
                assertTrue(out.firstPersonHand().isEmpty());
                assertTrue(out.scalings().isEmpty());
                assertTrue(out.scaling().isEmpty());
                assertTrue(out.scalingOptions().isEmpty());
                assertTrue(out.activeScalingOptions().isEmpty());
                assertTrue(out.copyRules().isEmpty());
                assertFalse(out.hideSkull());
                assertFalse(out.removeArmorOffset());
                assertFalse(out.removeBedOffset());
                assertFalse(out.invisGlow());
                assertTrue(out.rootPlan().isEmpty());

                var pose = session.sample(0, 0, Map.of(), token).pose();
                assertEquals(doc.bindPose().colorsRgba().length, pose.colorsRgba().length);
                assertArrayEquals(doc.bindPose().scales(), pose.scales(), 0f);
                assertArrayEquals(doc.bindPose().rotations(), pose.rotations(), 0f);
                assertArrayEquals(doc.bindPose().translations(), pose.translations(), 0f);
                assertArrayEquals(doc.bindPose().ownHidden(), pose.ownHidden());
                assertSame(out, session.effects(), "the empty snapshot is republished after sample");
            }
        }
        // Import resources are released only when the ImportResult and every session close.
        assertEquals(0, budget.used());
    }

    @Test void malformedRenderEffectsFallBackToAnEmptyOutputWithoutBreakingTheSession() throws Exception {
        var token = new CancellationToken();
        // Binary block 8 with a truncated GLOW is rejected by the codec at import; malformed
        // metadata (e.g. produced by another adapter or restored from durable storage) reaches
        // the session as JSON, where the strict plan rejects it but the session must keep working.
        var rig = skeleton("head", "cube/0");
        var badEffect = new JsonObject(Map.of("type", new JsonString("GLOW"))); // id missing
        var metadata = new JsonObject(Map.of("renderEffects",
                new JsonObject(Map.of("effects", new JsonArray(List.of(badEffect))))));
        var doc = new ModelDocument("bad-effect", "cpm-modern", rig, List.of(),
                BonePose.identity(rig.boneCount()), List.of(), List.of(), metadata);
        // The strict parser rejects the incomplete declaration; the session tolerates it.
        assertThrows(IllegalArgumentException.class, () -> ModernEffectPlan.parse(doc));
        var asset = assetOf(doc);
        try (asset) {
            var budget = new ResourceBudget(1 << 20);
            try (var session = new ModernSession(asset, budget)) {
                assertEquals(ModernEffectOutput.empty(), session.effects());
                assertTrue(session.effectPlan().isEmpty());
                assertEquals(0, session.effects().size());
                var pose = session.sample(0, 0, Map.of(), token).pose();
                assertNotNull(pose);
                assertEquals(doc.skeleton().boneCount(), pose.boneCount());
                assertEquals(ModernEffectOutput.empty(), session.effects(), "fallback persists after sampling");
            }
            assertEquals(0, budget.used());
        }
    }

    @Test void malformedMetadataShapesFallBackToAnEmptyOutput() {
        var rig = skeleton("head", "cube/0");
        var bind = BonePose.identity(rig.boneCount());
        record Bad(String name, JsonObject metadata) {}
        var malformed = List.of(
                new Bad("renderEffects is not an object", new JsonObject(Map.of("renderEffects", jsonString("nope")))),
                new Bad("effects is not an array", new JsonObject(Map.of(
                        "renderEffects", new JsonObject(Map.of("effects", jsonString("nope")))))),
                new Bad("effects is missing", new JsonObject(Map.of(
                        "renderEffects", new JsonObject(Map.of()))))
        );
        for (var entry : malformed) {
            var doc = new ModelDocument("bad-metadata", "cpm-modern", rig, List.of(), bind,
                    List.of(), List.of(), entry.metadata());
            assertThrows(IllegalArgumentException.class, () -> ModernEffectPlan.parse(doc), entry.name());
            var asset = assetOf(doc);
            try (asset) {
                var budget = new ResourceBudget(1 << 20);
                try (var session = new ModernSession(asset, budget)) {
                    assertEquals(ModernEffectOutput.empty(), session.effects(), entry.name());
                    assertEquals(0, session.effects().size(), entry.name());
                    var frame = session.sample(0, 0, Map.of(), new CancellationToken());
                    assertNotNull(frame.pose(), "pose is still produced: " + entry.name());
                    assertEquals(ModernEffectOutput.empty(), session.effects(), "empty snapshot persists: " + entry.name());
                }
                assertEquals(0, budget.used(), entry.name());
            }
        }
    }

    @Test void malformedRootInfoDoesNotDiscardValidEffects() {
        // Plan tolerates a malformed rootInfo as an empty root plan; the session output follows it.
        var rig = skeleton("head", "cube/0");
        var effects = new JsonArray(List.of(new JsonObject(new LinkedHashMap<>(Map.of(
                "type", new JsonString("HIDE_SKULL"), "flag", new JsonBoolean(true))))));
        var metadata = new JsonObject(new LinkedHashMap<>(Map.of(
                "renderEffects", new JsonObject(Map.of("effects", effects)),
                "rootInfo", jsonString("wrong-shape"))));
        var doc = new ModelDocument("bad-root", "cpm-modern", rig, List.of(), BonePose.identity(rig.boneCount()),
                List.of(), List.of(), metadata);
        var asset = assetOf(doc);
        try (asset) {
            var budget = new ResourceBudget(1 << 20);
            try (var session = new ModernSession(asset, budget)) {
                var out = session.effects();
                assertFalse(out.isEmpty());
                assertTrue(out.hideSkull());
                assertTrue(out.rootPlan().isEmpty());
            }
            assertEquals(0, budget.used());
        }
    }

    @Test void realKrystalSampleParsesItsEffectPlanIntoTheSession() throws Exception {
        Path path = null;
        for (String relative : new String[]{"../TestModel/KrystalV1.01.cpmmodel", "../../TestModel/KrystalV1.01.cpmmodel"}) {
            Path candidate = Path.of(relative);
            if (Files.isRegularFile(candidate)) { path = candidate.toAbsolutePath().normalize(); break; }
        }
        assumeTrue(path != null, "workspace TestModel/KrystalV1.01.cpmmodel not present");
        byte[] bytes = Files.readAllBytes(path);
        var budget = new ResourceBudget(512L << 20);
        var token = new CancellationToken();
        var source = new ModelSource("file", new ResourceKey(path.getFileName().toString()),
                key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, token))) {
            var asset = result.models().get(0).asset();
            var doc = asset.document();
            assertEquals("cpm-modern", doc.sourceFormat());
            // If the real sample had malformed effects, the session would silently fall back to an
            // empty output and this equality would fail instead of the session merely constructing.
            var expected = ModernEffectPlan.parse(doc);
            assertFalse(expected.isEmpty(), "Krystal carries render effect declarations");
            try (var session = new ModernSession(asset, budget)) {
                assertEquals(expected, session.effectPlan(), "Krystal plan parsed, not the empty fallback");
                assertEquals(expected.effects(), session.effects().effects());
                assertEquals(expected.rootPlan(), session.effects().rootPlan());
                System.out.println("KR_EFFECTS size=" + expected.size() + " modelScales=" + expected.modelScales().size()
                        + " scalings=" + expected.scalings().size() + " roots=" + expected.rootPlan().size());
                var pose = session.sample(0, 0, Map.of(), token).pose();
                assertNotNull(pose);
                assertEquals(doc.skeleton().boneCount(), pose.boneCount());
            }
        }
        assertEquals(0, budget.used());
    }

    @Test void emptyOutputIsAnImmutableValue() {
        var empty = ModernEffectOutput.empty();
        assertTrue(empty.isEmpty());
        assertEquals(0, empty.size());
        assertSame(empty.plan(), ModernEffectOutput.empty().plan(), "shared empty plan");
        assertEquals(empty, new ModernEffectOutput(ModernEffectPlan.parse(new JsonObject(Map.of()))));
        assertThrows(IllegalArgumentException.class, () -> new ModernEffectOutput(null));
        for (var list : List.of(empty.effects(), empty.modelScales(), empty.playerScales(),
                empty.firstPersonHands(), empty.itemRenderers(), empty.scalings(), empty.scalingOptions(),
                empty.activeScalingOptions(), empty.copyRules())) {
            assertTrue(list.isEmpty());
            assertThrows(UnsupportedOperationException.class, list::clear);
        }
        // An empty last SCALING declaration still installs an empty option list over earlier maps.
        var earlierOption = new JsonObject(new LinkedHashMap<>(Map.of(
                "option", new JsonNumber(0), "value", new JsonNumber(1.0))));
        var earlierScaling = new JsonObject(new LinkedHashMap<>(Map.of("type", new JsonString("SCALING"),
                "options", new JsonArray(List.of(earlierOption)))));
        var clearedScaling = new JsonObject(new LinkedHashMap<>(Map.of("type", new JsonString("SCALING"),
                "options", new JsonArray(List.of()))));
        var clearedEffects = new JsonObject(Map.of("effects", new JsonArray(List.of(earlierScaling, clearedScaling))));
        var cleared = new ModernEffectOutput(ModernEffectPlan.parse(new JsonObject(Map.of("renderEffects", clearedEffects))));
        assertEquals(1, cleared.scalingOptions().size(), "plan view retains the earlier option");
        assertTrue(cleared.scaling().isPresent(), "the last declaration exists");
        assertTrue(cleared.activeScalingOptions().isEmpty(), "the last declaration lists no options");
    }
}
