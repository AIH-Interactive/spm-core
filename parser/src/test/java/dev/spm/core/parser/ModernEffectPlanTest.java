package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernEffectPlan;
import dev.spm.core.format.cpm.ModernEffectPlan.*;
import dev.spm.core.format.cpm.ModernRootPlan;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import static org.junit.jupiter.api.Assertions.*;

class ModernEffectPlanTest {

    // ---------- synthetic .cpmmodel fixture: every decoded effect plus one unknown ordinal ----------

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
        boolean negative = value < 0; long magnitude = Math.abs((long) value);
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
    private static void block(ByteArrayOutputStream out, int tag, byte[] body) throws IOException {
        out.write(tag); varint(out, body.length); out.write(body);
    }
    private static ByteArrayOutputStream effect(ByteArrayOutputStream main, int ordinal) {
        var body = new ByteArrayOutputStream();
        body.write(ordinal);
        return body;
    }
    private static void effect(ByteArrayOutputStream main, ByteArrayOutputStream body) throws IOException {
        block(main, 8, body.toByteArray());
    }
    private static void vecI16(ByteArrayOutputStream out, int x, int y, int z) {
        i16(out, x); i16(out, y); i16(out, z);
    }

    private static byte[] allEffectsModel() throws IOException {
        var main = new ByteArrayOutputStream();
        // Three parentless head mesh-less cubes, as in ModernRootPlanTest: skeleton has head and cube/0..2.
        var cubes = new ByteArrayOutputStream();
        varint(cubes, 3);
        for (int i = 0; i < 3; i++) {
            cubes.write(0);                   // no mesh, no mirror / scale / extra
            varint(cubes, 0);                 // parent 0 = head
            for (int k = 0; k < 3; k++) svarint(cubes, i == 2 ? 682 : 0);
            for (int k = 0; k < 3; k++) i16(cubes, 0);
        }
        byte[] cubeBody = cubes.toByteArray();
        main.write(21); varint(main, cubeBody.length); main.write(cubeBody);

        // One ROOT_INFO: player HEAD, hidden, no transform.
        block(main, 22, new byte[]{1, 0});

        // 0 GLOW id 10
        var b = effect(main, 0); varint(b, 10); effect(main, b);
        // 1 SCALE id 10, mcScale 1364/682 = 2.0, scale (682, -682, 341) -> (1.0, -1.0, 0.5)
        b = effect(main, 1); varint(b, 10); i16(b, 1364); vecI16(b, 682, -682, 341); effect(main, b);
        // 2 HIDE id 12
        b = effect(main, 2); varint(b, 12); effect(main, b);
        // 3 COLOR id 13, rgb 0x123456
        b = effect(main, 3); varint(b, 13); b.write(0x12); b.write(0x34); b.write(0x56); effect(main, b);
        // 4 SINGLE_TEX id 14
        b = effect(main, 4); varint(b, 14); effect(main, b);
        // 5 PER_FACE_UV id 15, mask up(bit0) | north(bit2) | west(bit5) = 37; values in Direction order up,north,west.
        b = effect(main, 5); varint(b, 15); b.write(1 | 4 | 32);
        varint(b, 1); varint(b, 2); varint(b, 3); varint(b, 4); b.write(1);             // up: 1,2,3,4 rot 1
        varint(b, 5); varint(b, 6); varint(b, 7); varint(b, 8); b.write(2);             // north: 5,6,7,8 rot 2
        varint(b, 9); varint(b, 10); varint(b, 11); varint(b, 12); b.write(3);          // west: 9,10,11,12 rot 3
        effect(main, b);
        // 6 UV_OVERFLOW id 16, u 16, v 32
        b = effect(main, 6); varint(b, 16); varint(b, 16); varint(b, 32); effect(main, b);
        // 7 ITEM id 17 slot 2 (HEAD) slotId byte 255 -> -1
        b = effect(main, 7); varint(b, 17); b.write(2); b.write(255); effect(main, b);
        // 7 ITEM id 17 slot 5 (RIGHT_SHOULDER) slotId byte 4
        b = effect(main, 7); varint(b, 17); b.write(5); b.write(4); effect(main, b);
        // 8 HIDE_SKULL true
        b = effect(main, 8); b.write(1); effect(main, b);
        // 9 REMOVE_ARMOR_OFFSET true
        b = effect(main, 9); b.write(1); effect(main, b);
        // 10 EXTRUDE id 18
        b = effect(main, 10); varint(b, 18); effect(main, b);
        // 11 PLAYER_SCALE eyeHeight 165, hitboxWidth 120, hitboxHeight 180 -> 1.65, 1.2, 1.8
        b = effect(main, 11); i16(b, 165); i16(b, 120); i16(b, 180); effect(main, b);
        // 12 MODEL_SCALE pos (682,1364,2728) -> (1,2,4) px; rotation (16383,0,32767) raw -> radians; scale (682,682,2046) -> (1,1,3)
        b = effect(main, 12); vecI16(b, 682, 1364, 2728); vecI16(b, 16383, 0, 32767); vecI16(b, 682, 682, 2046); effect(main, b);
        // 13 SCALING #1: option 0 (ENTITY) 682 -> 1.0; option 4 (THIRD_PERSON) 341 -> 0.5; option 24 (SAFE_FALL_DISTANCE) 1364 -> 2.0
        b = effect(main, 13); b.write(0); i16(b, 682); b.write(4); i16(b, 341); b.write(24); i16(b, 1364); effect(main, b);
        // 13 SCALING #2: option 255 (outside the pinned table) 341 -> 0.5
        b = effect(main, 13); b.write(255); i16(b, 341); effect(main, b);
        // 14 COPY_TRANSFORM from 10 to 15, copy = bit0 | bit14 (16385) -> multiply float32 little-endian 1.5f
        b = effect(main, 14); varint(b, 10); varint(b, 15); varint(b, 1 | (1 << 14));
        int bits = Float.floatToIntBits(1.5f);
        b.write(bits & 255); b.write((bits >> 8) & 255); b.write((bits >> 16) & 255); b.write((bits >> 24) & 255);
        effect(main, b);
        // 14 COPY_TRANSFORM from 10 to 16, copy = bit0 | bit11 additive (2049), bit14 clear -> multiply 1.0 and no float bytes
        b = effect(main, 14); varint(b, 10); varint(b, 16); varint(b, 1 | (1 << 11)); effect(main, b);
        // 15 FIRST_PERSON_HAND: left then right, each pos/rotation/scale i16 triples.
        b = effect(main, 15);
        vecI16(b, 682, 0, -341); vecI16(b, 0, 16383, 0); vecI16(b, 682, 1364, 682);       // left
        vecI16(b, 0, 682, 0); vecI16(b, 0, 0, 32767); vecI16(b, 682, 682, 682);             // right
        effect(main, b);
        // 16 DISABLE_VANILLA id 19
        b = effect(main, 16); varint(b, 19); effect(main, b);
        // 17 REMOVE_BED_OFFSET, 18 INVIS_GLOW: markers with no payload.
        effect(main, effect(main, 17));
        effect(main, effect(main, 18));
        // 19 unknown ordinal -> codec emits type UNKNOWN_19 with no payload.
        effect(main, effect(main, 19));

        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    private static ModelDocument decodedModel() throws Exception {
        var budget = new ResourceBudget(8 << 20);
        var bytes = allEffectsModel();
        var source = new ModelSource("binary", new ResourceKey("all-effects.cpmmodel"), key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()))) {
            var document = result.models().get(0).asset().document();
            return document;
        }
    }

    // ---------- direct JSON helpers ----------

    private static JsonValue n(double value) { return new JsonNumber(value); }
    private static JsonValue s(String value) { return new JsonString(value); }
    private static JsonValue b(boolean value) { return new JsonBoolean(value); }
    private static JsonValue vec(double... values) {
        var items = new ArrayList<JsonValue>(values.length);
        for (double v : values) items.add(new JsonNumber(v));
        return new JsonArray(items);
    }
    private static JsonObject json(Object... pairs) {
        var map = new LinkedHashMap<String, JsonValue>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], (JsonValue) pairs[i + 1]);
        return new JsonObject(map);
    }
    private static LinkedHashMap<String, JsonValue> effect(String type, Object... pairs) {
        var map = new LinkedHashMap<String, JsonValue>();
        map.put("type", s(type));
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], (JsonValue) pairs[i + 1]);
        return map;
    }
    private static JsonObject effectObj(String type, Object... pairs) {
        return new JsonObject(effect(type, pairs));
    }
    private static JsonObject metadataWithEffects(JsonValue... effects) {
        return json("renderEffects", json("effects", new JsonArray(List.of(effects))));
    }
    private static JsonObject metadataWithRootInfo(JsonValue rootInfo) {
        return json("rootInfo", rootInfo);
    }
    private static JsonObject faceJson(int sx, int sy, int ex, int ey, int rotation) {
        return json("sx", n(sx), "sy", n(sy), "ex", n(ex), "ey", n(ey), "rotation", n(rotation));
    }
    private static JsonObject transformJson() {
        return json("pos", vec(0, 0, 0), "rotation", vec(0, 0, 0), "scale", vec(1, 1, 1));
    }
    private static Skeleton skeleton(String... names) {
        int[] parents = new int[names.length];
        Arrays.fill(parents, -1);
        return new Skeleton(List.of(names), parents, new float[names.length * 3]);
    }
    private static void assertIllegal(String messagePrefix, Executable call) {
        var error = assertThrows(IllegalArgumentException.class, call);
        assertNotNull(error.getMessage(), "exception should carry a clear message");
        assertTrue(error.getMessage().startsWith(messagePrefix),
                "message should start with [" + messagePrefix + "] but was [" + error.getMessage() + "]");
    }

    /** Canonical upstream type name of a typed declaration (the inverse of the parse switch). */
    private static String kind(Effect effect) {
        if (effect instanceof Glow) return "GLOW";
        if (effect instanceof Scale) return "SCALE";
        if (effect instanceof Hide) return "HIDE";
        if (effect instanceof Color) return "COLOR";
        if (effect instanceof SingleTexture) return "SINGLE_TEX";
        if (effect instanceof PerFaceUv) return "PER_FACE_UV";
        if (effect instanceof UvOverflow) return "UV_OVERFLOW";
        if (effect instanceof ItemRenderer) return "ITEM";
        if (effect instanceof HideSkull) return "HIDE_SKULL";
        if (effect instanceof RemoveArmorOffset) return "REMOVE_ARMOR_OFFSET";
        if (effect instanceof Extrude) return "EXTRUDE";
        if (effect instanceof PlayerScale) return "PLAYER_SCALE";
        if (effect instanceof ModelScale) return "MODEL_SCALE";
        if (effect instanceof Scaling) return "SCALING";
        if (effect instanceof CopyRule) return "COPY_TRANSFORM";
        if (effect instanceof FirstPersonHand) return "FIRST_PERSON_HAND";
        if (effect instanceof DisableVanilla) return "DISABLE_VANILLA";
        if (effect instanceof RemoveBedOffset) return "REMOVE_BED_OFFSET";
        if (effect instanceof InvisGlow) return "INVIS_GLOW";
        if (effect instanceof UnknownEffect unknown) return "UNKNOWN:" + unknown.type();
        throw new AssertionError("unhandled effect " + effect);
    }

    /** Complete, valid JSON fields for a known effect (extra fields are deliberately accepted/ignored). */
    private static LinkedHashMap<String, JsonValue> canonical(String type) {
        return switch (type) {
            case "GLOW" -> effect("GLOW", "id", n(10));
            case "SCALE" -> effect("SCALE", "id", n(10), "mcScale", n(2.0), "scale", vec(1, -1, 0.5));
            case "HIDE" -> effect("HIDE", "id", n(10));
            case "COLOR" -> effect("COLOR", "id", n(10), "rgb", n(0x123456));
            case "SINGLE_TEX" -> effect("SINGLE_TEX", "id", n(10));
            case "PER_FACE_UV" -> effect("PER_FACE_UV", "id", n(10), "faces", json("up", faceJson(1, 2, 3, 4, 1)));
            case "UV_OVERFLOW" -> effect("UV_OVERFLOW", "id", n(10), "u", n(16), "v", n(32));
            case "ITEM" -> effect("ITEM", "id", n(10), "slot", n(2), "slotId", n(-1));
            case "HIDE_SKULL" -> effect("HIDE_SKULL", "flag", b(true));
            case "REMOVE_ARMOR_OFFSET" -> effect("REMOVE_ARMOR_OFFSET", "flag", b(true));
            case "EXTRUDE" -> effect("EXTRUDE", "id", n(10));
            case "PLAYER_SCALE" -> effect("PLAYER_SCALE", "eyeHeight", n(1.65), "hitboxWidth", n(1.2), "hitboxHeight", n(1.8));
            case "MODEL_SCALE" -> effect("MODEL_SCALE", "pos", vec(1, 2, 4), "rotation", vec(0, 0, 0), "scale", vec(1, 1, 3));
            case "SCALING" -> effect("SCALING", "options", new JsonArray(List.of(json("option", n(0), "value", n(1.0)))));
            case "COPY_TRANSFORM" -> effect("COPY_TRANSFORM", "from", n(10), "to", n(11), "copy", n(1), "multiply", n(1.5));
            case "FIRST_PERSON_HAND" -> effect("FIRST_PERSON_HAND", "hands", json("left", transformJson(), "right", transformJson()));
            case "DISABLE_VANILLA" -> effect("DISABLE_VANILLA", "id", n(10));
            case "REMOVE_BED_OFFSET" -> effect("REMOVE_BED_OFFSET");
            case "INVIS_GLOW" -> effect("INVIS_GLOW");
            default -> throw new AssertionError("fixture missing for " + type);
        };
    }

    private record Required(String field, String wrongSuffix) {}
    private static final String NUMBER = "must be a JsonNumber";
    private static final String VECTOR = "must be a JsonArray of three finite numbers";
    private static final String OBJECT = "must be a JsonObject";
    private static final String ARRAY = "must be a JsonArray";
    private static final String BOOLEAN = "must be a JsonBoolean";
    private static List<Required> requiredFields(String type) {
        return switch (type) {
            case "GLOW", "HIDE", "SINGLE_TEX", "EXTRUDE", "DISABLE_VANILLA" -> List.of(new Required("id", NUMBER));
            case "SCALE" -> List.of(new Required("id", NUMBER), new Required("mcScale", NUMBER), new Required("scale", VECTOR));
            case "COLOR" -> List.of(new Required("id", NUMBER), new Required("rgb", NUMBER));
            case "PER_FACE_UV" -> List.of(new Required("id", NUMBER), new Required("faces", OBJECT));
            case "UV_OVERFLOW" -> List.of(new Required("id", NUMBER), new Required("u", NUMBER), new Required("v", NUMBER));
            case "ITEM" -> List.of(new Required("id", NUMBER), new Required("slot", NUMBER), new Required("slotId", NUMBER));
            case "HIDE_SKULL", "REMOVE_ARMOR_OFFSET" -> List.of(new Required("flag", BOOLEAN));
            case "PLAYER_SCALE" -> List.of(new Required("eyeHeight", NUMBER), new Required("hitboxWidth", NUMBER),
                    new Required("hitboxHeight", NUMBER));
            case "MODEL_SCALE" -> List.of(new Required("pos", VECTOR), new Required("rotation", VECTOR), new Required("scale", VECTOR));
            case "SCALING" -> List.of(new Required("options", ARRAY));
            case "COPY_TRANSFORM" -> List.of(new Required("from", NUMBER), new Required("to", NUMBER),
                    new Required("copy", NUMBER), new Required("multiply", NUMBER));
            case "FIRST_PERSON_HAND" -> List.of(new Required("hands", OBJECT));
            case "REMOVE_BED_OFFSET", "INVIS_GLOW" -> List.of();
            default -> throw new AssertionError("required-field fixture missing for " + type);
        };
    }

    // ---------- end-to-end: decoded Modern model ----------

    @Test void decodedCpmmodelAllEffectsBecomeTypedImmutablePlan() throws Exception {
        var doc = decodedModel();
        var metadataBefore = doc.metadata();
        var plan = ModernEffectPlan.parse(doc);

        // Parsing is read-only over the document metadata.
        assertEquals(metadataBefore, doc.metadata());
        assertSame(doc.metadata(), doc.metadata());
        assertEquals(23, plan.size());
        assertFalse(plan.isEmpty());
        assertEquals(19, ModernEffectPlan.EFFECT_TYPES.size());
        assertEquals(ModernEffectPlan.parse(doc.metadata(), doc.skeleton()).effects(), plan.effects());

        double halfTurn = 32767 * (2 * Math.PI / 65535.0);
        double quarterTurn = 16383 * (2 * Math.PI / 65535.0);
        var up = new FaceUv(1, 2, 3, 4, 1);
        var north = new FaceUv(5, 6, 7, 8, 2);
        var west = new FaceUv(9, 10, 11, 12, 3);
        var left = new PartTransform(new Vec3(1.0, 0.0, -0.5), new Vec3(0.0, quarterTurn, 0.0), new Vec3(1.0, 2.0, 1.0));
        var right = new PartTransform(new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, 0.0, halfTurn), new Vec3(1.0, 1.0, 1.0));
        var rule = new CopyRule(10, 15, 1 | (1 << 14), 1.5);
        var additiveRule = new CopyRule(10, 16, 1 | (1 << 11), 1.0);
        var scalingOne = new Scaling(List.of(new ScalingOption(0, 1.0), new ScalingOption(4, 0.5),
                new ScalingOption(24, 2.0)));
        var scalingTwo = new Scaling(List.of(new ScalingOption(255, 0.5)));

        var expectedEffects = List.<Effect>of(
                new Glow(10),
                new Scale(10, 2.0, new Vec3(1.0, -1.0, 0.5)),
                new Hide(12),
                new Color(13, 0x123456),
                new SingleTexture(14),
                new PerFaceUv(15, Map.of("up", up, "north", north, "west", west)),
                new UvOverflow(16, 16, 32),
                new ItemRenderer(17, 2, -1),
                new ItemRenderer(17, 5, 4),
                new HideSkull(true),
                new RemoveArmorOffset(true),
                new Extrude(18),
                new PlayerScale(1.65, 1.2, 1.8),
                new ModelScale(new Vec3(1.0, 2.0, 4.0), new Vec3(quarterTurn, 0.0, halfTurn), new Vec3(1.0, 1.0, 3.0)),
                scalingOne,
                scalingTwo,
                rule,
                additiveRule,
                new FirstPersonHand(left, right),
                new DisableVanilla(19),
                new RemoveBedOffset(),
                new InvisGlow(),
                new UnknownEffect("UNKNOWN_19"));
        assertEquals(expectedEffects, plan.effects());
        assertEquals(new HashSet<>(ModernEffectPlan.EFFECT_TYPES), plan.effects().stream()
                .filter(e -> !(e instanceof UnknownEffect)).map(ModernEffectPlanTest::kind).collect(java.util.stream.Collectors.toSet()),
                "one declaration of each of the 19 upstream RENDER_EFFECT kinds is decoded and typed");

        assertEquals(List.of(new Glow(10)), plan.glows());
        // SCALE is the per-cube layer: mcScale 1364/682, meshScale components 682/-682/341 over 682.
        assertEquals(List.of(new Scale(10, 1364 / 682.0, new Vec3(682 / 682.0, -682 / 682.0, 341 / 682.0))), plan.scales());
        assertEquals(-1.0, plan.scales().get(0).scale().y(), 0.0);
        assertEquals(List.of(new Hide(12)), plan.hides());
        assertEquals(List.of(new Color(13, 0x123456)), plan.colors());
        assertEquals(List.of(new SingleTexture(14)), plan.singleTexture());
        assertEquals(List.of(new UvOverflow(16, 16, 32)), plan.uvOverflow());
        assertEquals(List.of(new ItemRenderer(17, 2, -1), new ItemRenderer(17, 5, 4)), plan.itemRenderers());
        assertEquals(List.of(new Extrude(18)), plan.extrudes());
        assertEquals(List.of(new PlayerScale(165 / 100.0, 120 / 100.0, 180 / 100.0)), plan.playerScales());
        // MODEL_SCALE is the whole-player root layer, kept separate from per-cube SCALE.
        assertEquals(List.of(new ModelScale(new Vec3(682 / 682.0, 1364 / 682.0, 2728 / 682.0),
                new Vec3(16383 * (2 * Math.PI / 65535.0), 0.0, 32767 * (2 * Math.PI / 65535.0)),
                new Vec3(682 / 682.0, 682 / 682.0, 2046 / 682.0))), plan.modelScales());
        assertEquals(new Vec3(1, 2, 4), plan.modelScales().get(0).pos());
        assertEquals(3.0, plan.modelScales().get(0).scale().z(), 0.0);
        assertEquals(Math.PI / 2, plan.modelScales().get(0).rotation().x(), 1e-4);
        assertEquals(Math.PI, plan.modelScales().get(0).rotation().z(), 1e-4);
        assertNotEquals(plan.scales().get(0).mcScale(), plan.modelScales().get(0).scale().x());

        var perFace = plan.perFaceUv().get(0);
        assertEquals(15, perFace.id());
        assertEquals(up, perFace.faces().get("up"));
        assertEquals(north, perFace.faces().get("north"));
        assertEquals(west, perFace.faces().get("west"));
        assertEquals(3, perFace.faces().size());
        assertFalse(perFace.faces().containsKey("down"));
        assertFalse(perFace.faces().containsKey("south"));
        assertFalse(perFace.faces().containsKey("east"));
        assertEquals(List.of("up", "north", "west"), List.copyOf(perFace.faces().keySet()));

        assertEquals(List.of(scalingOne, scalingTwo), plan.scalings());
        assertEquals(List.of(new ScalingOption(0, 1.0), new ScalingOption(4, 0.5),
                new ScalingOption(24, 2.0), new ScalingOption(255, 0.5)), plan.scalingOptions());
        assertEquals(List.of(rule, additiveRule), plan.copyRules());
        assertTrue(rule.hasMultiplier());
        assertFalse(additiveRule.hasMultiplier());
        assertEquals(1.0, additiveRule.multiply(), 0.0);
        assertEquals(List.of(new FirstPersonHand(left, right)), plan.firstPersonHands());
        assertEquals(quarterTurn, plan.firstPersonHands().get(0).left().rotation().y(), 0.0);
        assertEquals(-0.5, plan.firstPersonHands().get(0).left().pos().z(), 0.0);
        assertEquals(halfTurn, plan.firstPersonHands().get(0).right().rotation().z(), 0.0);
        assertEquals(plan.firstPersonHands().get(0).right().scale().x(), 1.0);
        assertEquals(List.of(new DisableVanilla(19)), plan.disableVanilla());
        assertEquals(List.of(new UnknownEffect("UNKNOWN_19")), plan.unknown());
        assertTrue(plan.hideSkull());
        assertTrue(plan.removeArmorOffset());
        assertTrue(plan.removeBedOffset());
        assertTrue(plan.invisGlow());

        // rootInfo travels with the plan through ModernRootPlan and resolves against the document rig.
        var roots = plan.rootPlan();
        assertEquals(roots, plan.roots());
        assertSame(roots, plan.rootPlan());
        assertEquals(1, roots.size());
        var binding = roots.bindings().get(0);
        assertEquals("HEAD", binding.root());
        assertEquals("PLAYER", binding.rootClass());
        assertTrue(binding.hidden());
        assertFalse(binding.disableVanilla());
        assertFalse(binding.isCopy());
        assertEquals(doc.skeleton().names().indexOf("head"), roots.boneIndex(0));
        assertTrue(roots.boneIndex(0) >= 0);
        assertEquals(ModernRootPlan.parse(doc), roots);

        // Without a skeleton the bindings stay but indices no longer resolve; effects are unchanged.
        var withoutRig = ModernEffectPlan.parse(doc.metadata());
        assertEquals(plan.effects(), withoutRig.effects());
        assertEquals(roots.bindings(), withoutRig.rootPlan().bindings());
        assertEquals(-1, withoutRig.rootPlan().boneIndex(0));
        assertEquals(plan, ModernEffectPlan.parse(doc.metadata(), doc.skeleton()));
        assertEquals(plan, ModernEffectPlan.parse(doc));
        assertEquals(plan.hashCode(), ModernEffectPlan.parse(doc).hashCode());
        assertTrue(plan.toString().contains("ModernEffectPlan"));
    }

    // ---------- missing metadata / envelope ----------

    @Test void missingMetadataYieldsEmptyPlanAndNullsAreRejected() {
        var bare = new JsonObject(Map.of());
        var noRig = ModernEffectPlan.parse(bare);
        assertTrue(noRig.isEmpty());
        assertEquals(0, noRig.size());
        assertEquals(List.of(), noRig.effects());
        assertTrue(noRig.rootPlan().isEmpty());
        assertFalse(noRig.hideSkull());
        assertFalse(noRig.removeArmorOffset());
        assertFalse(noRig.removeBedOffset());
        assertFalse(noRig.invisGlow());
        assertEquals(List.of(), noRig.glows());
        assertEquals(List.of(), noRig.scales());
        assertEquals(List.of(), noRig.hides());
        assertEquals(List.of(), noRig.colors());
        assertEquals(List.of(), noRig.singleTexture());
        assertEquals(List.of(), noRig.perFaceUv());
        assertEquals(List.of(), noRig.uvOverflow());
        assertEquals(List.of(), noRig.itemRenderers());
        assertEquals(List.of(), noRig.extrudes());
        assertEquals(List.of(), noRig.playerScales());
        assertEquals(List.of(), noRig.modelScales());
        assertEquals(List.of(), noRig.scalings());
        assertEquals(List.of(), noRig.scalingOptions());
        assertEquals(List.of(), noRig.copyRules());
        assertEquals(List.of(), noRig.firstPersonHands());
        assertEquals(List.of(), noRig.disableVanilla());
        assertEquals(List.of(), noRig.unknown());

        var emptyEffects = ModernEffectPlan.parse(json("renderEffects", json("effects", new JsonArray(List.of()))));
        assertTrue(emptyEffects.isEmpty());
        assertEquals(noRig, emptyEffects);
        assertEquals(noRig.hashCode(), emptyEffects.hashCode());

        assertEquals(noRig, ModernEffectPlan.parse(metadataWithRootInfo(new JsonArray(List.of()))));
        assertEquals(noRig, ModernEffectPlan.parse(metadataWithRootInfo(s("malformed"))));

        var rig = skeleton("head");
        var doc = new ModelDocument("plan-test", "cpm-modern", rig, List.of(), BonePose.identity(1),
                List.of(), List.of(), bare);
        var fromDoc = ModernEffectPlan.parse(doc);
        assertTrue(fromDoc.isEmpty());
        assertTrue(fromDoc.rootPlan().isEmpty());
        assertEquals(noRig, ModernEffectPlan.parse(bare, rig));
        assertEquals(noRig, ModernEffectPlan.parse(bare, null));

        assertIllegal("document must not be null", () -> ModernEffectPlan.parse((ModelDocument) null));
        assertIllegal("metadata must not be null", () -> ModernEffectPlan.parse((JsonObject) null));
        assertIllegal("metadata must not be null", () -> ModernEffectPlan.parse((JsonObject) null, rig));

        // Bare metadata that only carries rootInfo yields empty effects but keeps the root bindings.
        var validRoot = json("root", s("HEAD"), "rootClass", s("PLAYER"), "hidden", b(true),
                "disableVanilla", b(false), "pos", vec(0, 0, 0), "rotation", vec(0, 0, 0));
        var rootOnly = ModernEffectPlan.parse(metadataWithRootInfo(new JsonArray(List.of(validRoot))), rig);
        assertTrue(rootOnly.isEmpty());
        assertEquals(1, rootOnly.rootPlan().size());
        assertEquals("HEAD", rootOnly.rootPlan().bindings().get(0).root());
        assertEquals(0, rootOnly.rootPlan().boneIndex(0));
        assertTrue(rootOnly.rootPlan().resolve(0).resolved());
    }

    @Test void unknownTypesAreRetainedInWireOrderAndNeverBreakKnownEffects() {
        var future = effectObj("FUTURE_EFFECT", "id", n(1), "payload", vec(1, 2, 3), "flag", s("not a boolean"));
        var codecUnknown = effectObj("UNKNOWN_19");
        var plan = ModernEffectPlan.parse(metadataWithEffects(future, codecUnknown,
                effectObj("GLOW", "id", n(10)), effectObj("UNKNOWN_999", "id", b(true))));
        assertEquals(4, plan.size());
        assertEquals(List.of(new Glow(10)), plan.glows());
        assertEquals(List.of(new UnknownEffect("FUTURE_EFFECT"), new UnknownEffect("UNKNOWN_19"),
                new UnknownEffect("UNKNOWN_999")), plan.unknown());
        assertEquals("FUTURE_EFFECT", plan.unknown().get(0).type());
        assertEquals(new UnknownEffect("FUTURE_EFFECT"), plan.effects().get(0));
        assertEquals("FUTURE_EFFECT", plan.unknown().get(0).type());
        assertTrue(plan.effects().get(2) instanceof Glow);
        assertEquals(List.of(), plan.hides());
        assertEquals(List.of(), plan.scales());
        assertEquals(List.of(), plan.modelScales());
        assertFalse(plan.hideSkull());
        assertFalse(plan.removeArmorOffset());
        assertFalse(plan.removeBedOffset());
        assertFalse(plan.invisGlow());
        assertEquals(1, ModernEffectPlan.parse(metadataWithEffects(codecUnknown)).unknown().size());
    }

    @Test void malformedEnvelopeAndEffectTypesReportClearPathErrors() {
        String path = "metadata.renderEffects.effects[0]";
        assertIllegal("metadata.renderEffects must be a JsonObject", () -> ModernEffectPlan.parse(json("renderEffects", s("bad"))));
        assertIllegal("metadata.renderEffects must be a JsonObject", () -> ModernEffectPlan.parse(json("renderEffects", JsonNull.INSTANCE)));
        assertIllegal("metadata.renderEffects must be a JsonObject", () -> ModernEffectPlan.parse(json("renderEffects", new JsonArray(List.of()))));
        assertIllegal("metadata.renderEffects.effects is required", () -> ModernEffectPlan.parse(json("renderEffects", new JsonObject(Map.of()))));
        assertIllegal("metadata.renderEffects.effects must be a JsonArray", () -> ModernEffectPlan.parse(json("renderEffects", json("effects", JsonNull.INSTANCE))));
        assertIllegal("metadata.renderEffects.effects must be a JsonArray", () -> ModernEffectPlan.parse(json("renderEffects", json("effects", new JsonObject(Map.of())))));
        assertIllegal(path + " must be a JsonObject", () -> ModernEffectPlan.parse(metadataWithEffects(s("GLOW"))));
        assertIllegal(path + " must be a JsonObject", () -> ModernEffectPlan.parse(metadataWithEffects(JsonNull.INSTANCE)));
        assertIllegal(path + " must be a JsonObject", () -> ModernEffectPlan.parse(metadataWithEffects(new JsonArray(List.of()))));
        assertIllegal(path + ".type is required", () -> ModernEffectPlan.parse(metadataWithEffects(json("id", n(10)))));
        assertIllegal(path + ".type must be a JsonString", () -> ModernEffectPlan.parse(metadataWithEffects(json("type", n(7), "id", n(10)))));
        assertIllegal(path + ".type must be a JsonString", () -> ModernEffectPlan.parse(metadataWithEffects(json("type", new JsonObject(Map.of()), "id", n(10)))));

        // Type validation happens before payload parsing, so a later malformed entry names its own index.
        var good = effectObj("GLOW", "id", n(10));
        var bad = effectObj("HIDE", "id", n(10)).with("id", s("not numeric"));
        assertIllegal("metadata.renderEffects.effects[1].id must be a JsonNumber", () -> ModernEffectPlan.parse(metadataWithEffects(good, bad)));
    }

    // ---------- per-kind required fields and nested structures ----------

    @Test void everyKnownEffectRequiresEveryFieldAndRejectsWrongJsonTypes() {
        int checkedTypes = 0;
        for (String type : ModernEffectPlan.EFFECT_TYPES) {
            String path = "metadata.renderEffects.effects[0]";
            var complete = canonical(type);
            var positive = ModernEffectPlan.parse(metadataWithEffects(new JsonObject(complete)));
            assertEquals(1, positive.size(), type);
            assertEquals(1, positive.effects().size(), type);
            assertFalse(positive.effects().get(0) instanceof UnknownEffect, type + " must be recognised");
            assertEquals(type, kind(positive.effects().get(0)), type + " must map to its typed record");
            assertTrue(positive.unknown().isEmpty(), type);

            for (var required : requiredFields(type)) {
                var missing = new LinkedHashMap<>(complete);
                missing.remove(required.field());
                assertIllegal(path + "." + required.field() + " is required", () -> ModernEffectPlan.parse(metadataWithEffects(new JsonObject(missing))));
                var wrong = new LinkedHashMap<>(complete);
                wrong.put(required.field(), s("bad"));
                assertIllegal(path + "." + required.field() + " " + required.wrongSuffix(), () -> ModernEffectPlan.parse(metadataWithEffects(new JsonObject(wrong))));
            }
            // Extra/unknown fields on a known effect are ignored and do not change the plan.
            var extra = new LinkedHashMap<>(complete);
            extra.put("futureField", json("anything", vec(1, 2, 3)));
            assertEquals(positive, ModernEffectPlan.parse(metadataWithEffects(new JsonObject(extra))), type);
            checkedTypes++;
        }
        assertEquals(19, checkedTypes);
        assertEquals(List.of("GLOW", "SCALE", "HIDE", "COLOR", "SINGLE_TEX", "PER_FACE_UV", "UV_OVERFLOW",
                "ITEM", "HIDE_SKULL", "REMOVE_ARMOR_OFFSET", "EXTRUDE", "PLAYER_SCALE", "MODEL_SCALE", "SCALING",
                "COPY_TRANSFORM", "FIRST_PERSON_HAND", "DISABLE_VANILLA", "REMOVE_BED_OFFSET", "INVIS_GLOW"),
                ModernEffectPlan.EFFECT_TYPES);
    }

    @Test void outOfRangeAndNonIntegerScalarsAreRejectedWithPaths() {
        String path = "metadata.renderEffects.effects[0]";
        assertIllegal(path + ".id must be an integer in [0, 2147483647], got -1.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("GLOW", "id", n(-1)))));
        assertIllegal(path + ".id must be an integer in [0, 2147483647], got 10.5",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("GLOW", "id", n(10.5)))));
        assertIllegal(path + ".id must be an integer in [0, 2147483647], got 1.0E20",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("HIDE", "id", n(1e20)))));
        assertIllegal(path + ".id must be a JsonNumber",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("GLOW", "id", JsonNull.INSTANCE))));

        assertIllegal(path + ".scale must contain exactly 3 components, got 2",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALE", "id", n(10), "mcScale", n(1), "scale", vec(1, 2)))));
        assertIllegal(path + ".scale must be a JsonArray of three finite numbers",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALE", "id", n(10), "mcScale", n(1), "scale", JsonNull.INSTANCE))));
        assertIllegal(path + ".scale[1] must be a JsonNumber",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALE", "id", n(10), "mcScale", n(1),
                        "scale", new JsonArray(List.of(n(1), s("2"), n(3)))))));

        assertIllegal(path + ".rgb must be an integer in [0, 16777215], got -1.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("COLOR", "id", n(10), "rgb", n(-1)))));
        assertIllegal(path + ".rgb must be an integer in [0, 16777215], got " + (double) 0x1000000,
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("COLOR", "id", n(10), "rgb", n(0x1000000)))));
        assertIllegal(path + ".rgb must be an integer in [0, 16777215], got 1.5",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("COLOR", "id", n(10), "rgb", n(1.5)))));
        assertEquals(0xFFFFFF, ModernEffectPlan.parse(metadataWithEffects(effectObj("COLOR", "id", n(10), "rgb", n(0xFFFFFF)))).colors().get(0).rgb());
        assertEquals(0, ModernEffectPlan.parse(metadataWithEffects(effectObj("COLOR", "id", n(10), "rgb", n(0)))).colors().get(0).rgb());

        assertIllegal(path + ".u must be an integer in [0, 2147483647], got -1.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("UV_OVERFLOW", "id", n(10), "u", n(-1), "v", n(0)))));
        assertIllegal(path + ".v must be an integer in [0, 2147483647], got 4.5",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("UV_OVERFLOW", "id", n(10), "u", n(0), "v", n(4.5)))));

        assertIllegal(path + ".slot must be an integer in [0, 255], got 256.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("ITEM", "id", n(10), "slot", n(256), "slotId", n(0)))));
        assertIllegal(path + ".slot must be an integer in [0, 255], got -1.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("ITEM", "id", n(10), "slot", n(-1), "slotId", n(0)))));
        assertIllegal(path + ".slot must be an integer in [0, 255], got 1.5",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("ITEM", "id", n(10), "slot", n(1.5), "slotId", n(0)))));
        assertIllegal(path + ".slotId must be an integer in [-128, 127], got -129.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("ITEM", "id", n(10), "slot", n(0), "slotId", n(-129)))));
        assertIllegal(path + ".slotId must be an integer in [-128, 127], got 128.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("ITEM", "id", n(10), "slot", n(0), "slotId", n(128)))));
        var itemBounds = ModernEffectPlan.parse(metadataWithEffects(
                effectObj("ITEM", "id", n(10), "slot", n(0), "slotId", n(-128)),
                effectObj("ITEM", "id", n(11), "slot", n(255), "slotId", n(127))));
        assertEquals(List.of(new ItemRenderer(10, 0, -128), new ItemRenderer(11, 255, 127)), itemBounds.itemRenderers());

        var completeCopy = canonical("COPY_TRANSFORM");
        for (String field : List.of("from", "to")) {
            var badId = new LinkedHashMap<>(completeCopy);
            badId.put(field, n(-1));
            assertIllegal(path + "." + field + " must be an integer in [0, 2147483647], got -1.0",
                    () -> ModernEffectPlan.parse(metadataWithEffects(new JsonObject(badId))));
        }
        var badMask = new LinkedHashMap<>(completeCopy);
        badMask.put("copy", n(-1));
        assertIllegal(path + ".copy must be an integer in [0, 2147483647], got -1.0",
                () -> ModernEffectPlan.parse(metadataWithEffects(new JsonObject(badMask))));
        var fractionalMask = new LinkedHashMap<>(completeCopy);
        fractionalMask.put("copy", n(1.25));
        assertIllegal(path + ".copy must be an integer in [0, 2147483647], got 1.25",
                () -> ModernEffectPlan.parse(metadataWithEffects(new JsonObject(fractionalMask))));
        // The codec emits multiply 1.0 when bit 14 is clear; the plan keeps any finite JSON number.
        var noMultiplyFlag = new LinkedHashMap<>(completeCopy);
        noMultiplyFlag.put("copy", n(1));
        noMultiplyFlag.remove("multiply");
        assertIllegal(path + ".multiply is required", () -> ModernEffectPlan.parse(metadataWithEffects(new JsonObject(noMultiplyFlag))));
    }

    @Test void perFaceUvKeepsOnlyPresentFacesInCanonicalOrderWithRawCoordinates() {
        var faces = new LinkedHashMap<String, JsonValue>();
        faces.put("WEST", faceJson(9, 10, 11, 12, 3));      // out of canonical order and upper-case
        faces.put("up", faceJson(1, 2, 3, 4, 1));
        faces.put("north", faceJson(5, 6, 7, 8, 2));
        var plan = ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(faces))));
        var perFace = plan.perFaceUv().get(0);
        assertEquals(15, perFace.id());
        assertEquals(List.of("up", "north", "west"), List.copyOf(perFace.faces().keySet()));
        assertEquals(3, perFace.faces().size());
        assertEquals(new FaceUv(1, 2, 3, 4, 1), perFace.faces().get("up"));
        assertEquals(new FaceUv(5, 6, 7, 8, 2), perFace.faces().get("north"));
        assertEquals(new FaceUv(9, 10, 11, 12, 3), perFace.faces().get("west"));
        assertNull(perFace.faces().get("down"));
        assertEquals(List.of("up", "down", "north", "south", "east", "west"), ModernEffectPlan.DIRECTIONS);
        assertEquals(List.of("ROT_0", "ROT_90", "ROT_180", "ROT_270"), ModernEffectPlan.FACE_ROTATIONS);

        // Empty face map is syntactically valid: no face override.
        var emptyFaces = ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(Map.of()))));
        assertTrue(emptyFaces.perFaceUv().get(0).faces().isEmpty());

        String path = "metadata.renderEffects.effects[0].faces";
        var unknownFace = new LinkedHashMap<String, JsonValue>();
        unknownFace.put("left", faceJson(0, 0, 1, 1, 0));
        assertIllegal(path + " has unknown face direction 'left'; expected one of [up, down, north, south, east, west]",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(unknownFace)))));
        var numericFace = new LinkedHashMap<String, JsonValue>();
        numericFace.put("up", n(1));
        assertIllegal(path + ".up must be a JsonObject",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(numericFace)))));
        var duplicateFace = new LinkedHashMap<String, JsonValue>();
        duplicateFace.put("up", faceJson(0, 0, 1, 1, 0));
        duplicateFace.put("UP", faceJson(0, 0, 1, 1, 0));
        assertIllegal(path + " declares direction 'up' more than once",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(duplicateFace)))));

        for (String field : List.of("sx", "sy", "ex", "ey", "rotation")) {
            for (int remove = 0; remove < 2; remove++) {
                var face = new LinkedHashMap<>(faceJson(1, 2, 3, 4, 1).values());
                if (remove == 1) face.remove(field);
                else face.put(field, s("bad"));
                var holder = new LinkedHashMap<String, JsonValue>();
                holder.put("up", new JsonObject(face));
                if (remove == 1) {
                    assertIllegal(path + ".up." + field + " is required",
                            () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(holder)))));
                } else {
                    assertIllegal(path + ".up." + field + " must be a JsonNumber",
                            () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(holder)))));
                }
            }
        }
        for (String coordinate : List.of("sx", "sy", "ex", "ey")) {
            var face = new LinkedHashMap<>(faceJson(1, 2, 3, 4, 1).values());
            face.put(coordinate, n(-1));
            var holder = new LinkedHashMap<String, JsonValue>();
            holder.put("up", new JsonObject(face));
            assertIllegal(path + ".up." + coordinate + " must be an integer in [0, 2147483647], got -1.0",
                    () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(holder)))));
        }
        for (double badRotation : new double[]{-1, 4, 1.5}) {
            var face = new LinkedHashMap<>(faceJson(1, 2, 3, 4, 1).values());
            face.put("rotation", n(badRotation));
            var holder = new LinkedHashMap<String, JsonValue>();
            holder.put("up", new JsonObject(face));
            assertIllegal(path + ".up.rotation must be an integer in [0, 3], got " + badRotation,
                    () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("PER_FACE_UV", "id", n(15), "faces", new JsonObject(holder)))));
        }
    }

    @Test void firstPersonHandAndScalingNestedFieldsAreValidated() {
        String path = "metadata.renderEffects.effects[0]";
        var completeHands = json("left", transformJson(), "right", transformJson());

        var missingLeft = new LinkedHashMap<String, JsonValue>();
        missingLeft.put("right", transformJson());
        assertIllegal(path + ".hands.left is required",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", new JsonObject(missingLeft)))));
        var missingRight = new LinkedHashMap<String, JsonValue>();
        missingRight.put("left", transformJson());
        assertIllegal(path + ".hands.right is required",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", new JsonObject(missingRight)))));
        assertIllegal(path + ".hands.left must be a JsonObject",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", json("left", n(1), "right", transformJson())))));
        assertIllegal(path + ".hands.right must be a JsonObject",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", json("left", transformJson(), "right", JsonNull.INSTANCE)))));
        assertIllegal(path + ".hands must be a JsonObject",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", JsonNull.INSTANCE))));

        for (String side : List.of("left", "right")) {
            for (String field : List.of("pos", "rotation", "scale")) {
                for (int mode = 0; mode < 3; mode++) {
                    var transform = new LinkedHashMap<>(transformJson().values());
                    if (mode == 0) transform.remove(field);
                    else if (mode == 1) transform.put(field, s("bad"));
                    else transform.put(field, vec(1, 2));
                    var sides = new LinkedHashMap<String, JsonValue>();
                    sides.put("left", transformJson());
                    sides.put("right", transformJson());
                    sides.put(side, new JsonObject(transform));
                    String target = path + ".hands." + side + "." + field;
                    if (mode == 0) {
                        assertIllegal(target + " is required",
                                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", new JsonObject(sides)))));
                    } else if (mode == 1) {
                        assertIllegal(target + " " + VECTOR,
                                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", new JsonObject(sides)))));
                    } else {
                        assertIllegal(target + " must contain exactly 3 components, got 2",
                                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("FIRST_PERSON_HAND", "hands", new JsonObject(sides)))));
                    }
                }
            }
        }
        assertEquals(completeHands, json("left", transformJson(), "right", transformJson()));

        // SCALING keeps declaration boundaries and the raw option ordinals, including ones outside the pinned table.
        var plan = ModernEffectPlan.parse(metadataWithEffects(
                effectObj("SCALING", "options", new JsonArray(List.of(
                        json("option", n(0), "value", n(1.0)), json("option", n(24), "value", n(2.0))))),
                effectObj("GLOW", "id", n(10)),
                effectObj("SCALING", "options", new JsonArray(List.of(
                        json("option", n(255), "value", n(0.5)), json("option", n(4), "value", n(0.25))))),
                effectObj("SCALING", "options", new JsonArray(List.of()))));
        assertEquals(3, plan.scalings().size());
        assertEquals(List.of(new ScalingOption(0, 1.0), new ScalingOption(24, 2.0)), plan.scalings().get(0).options());
        assertEquals(List.of(new ScalingOption(255, 0.5), new ScalingOption(4, 0.25)), plan.scalings().get(1).options());
        assertEquals(List.of(), plan.scalings().get(2).options());
        assertEquals(List.of(new ScalingOption(0, 1.0), new ScalingOption(24, 2.0), new ScalingOption(255, 0.5),
                new ScalingOption(4, 0.25)), plan.scalingOptions());
        assertEquals(List.of(new Glow(10)), plan.glows());
        assertEquals(List.of("ENTITY", "SAFE_FALL_DISTANCE", "UNKNOWN_255", "THIRD_PERSON"),
                plan.scalingOptions().stream().map(o -> ModernEffectPlan.scalingOptionName(o.option())).toList());
        assertEquals("UNKNOWN_25", ModernEffectPlan.scalingOptionName(25));
        assertEquals("UNKNOWN_-1", ModernEffectPlan.scalingOptionName(-1));
        assertEquals(25, ModernEffectPlan.SCALING_OPTIONS.size());
        assertEquals("ENTITY", ModernEffectPlan.scalingOptionName(0));
        assertEquals("HEALTH", ModernEffectPlan.scalingOptionName(16));
        assertEquals("SAFE_FALL_DISTANCE", ModernEffectPlan.scalingOptionName(24));

        var optionPath = path + ".options[0]";
        assertIllegal(path + ".options[0] must be a JsonObject",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALING", "options", new JsonArray(List.of(n(1)))))));
        assertIllegal(optionPath + ".option is required",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALING", "options", new JsonArray(List.of(json("value", n(1.0))))))));
        assertIllegal(optionPath + ".option must be a JsonNumber",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALING", "options", new JsonArray(List.of(json("option", s("0"), "value", n(1.0))))))));
        assertIllegal(optionPath + ".value is required",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALING", "options", new JsonArray(List.of(json("option", n(0))))))));
        assertIllegal(optionPath + ".value must be a JsonNumber",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALING", "options", new JsonArray(List.of(json("option", n(0), "value", s("one"))))))));
        for (double bad : new double[]{-1, 256, 1.5}) {
            assertIllegal(optionPath + ".option must be an integer in [0, 255], got " + bad,
                    () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALING", "options",
                            new JsonArray(List.of(json("option", n(bad), "value", n(1.0))))))));
        }
        assertIllegal(path + ".options must be a JsonArray",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("SCALING", "options", new JsonObject(Map.of())))));
    }

    // ---------- scalar flag semantics ----------

    @Test void scalarFlagsUseUpstreamLastAssignmentSemanticsAndMarkersStayTrue() {
        var plan = ModernEffectPlan.parse(metadataWithEffects(
                effectObj("HIDE_SKULL", "flag", b(true)),
                effectObj("REMOVE_ARMOR_OFFSET", "flag", b(true)),
                effectObj("REMOVE_BED_OFFSET"),
                effectObj("INVIS_GLOW"),
                effectObj("DISABLE_VANILLA", "id", n(10)),
                effectObj("HIDE_SKULL", "flag", b(false)),
                effectObj("REMOVE_ARMOR_OFFSET", "flag", b(false)),
                effectObj("REMOVE_BED_OFFSET"),
                effectObj("INVIS_GLOW")));
        assertFalse(plan.hideSkull(), "last HIDE_SKULL assignment wins");
        assertFalse(plan.removeArmorOffset(), "last REMOVE_ARMOR_OFFSET assignment wins");
        assertTrue(plan.removeBedOffset(), "markers only ever set true");
        assertTrue(plan.invisGlow(), "markers only ever set true");
        assertEquals(List.of(new HideSkull(true), new HideSkull(false)), plan.effects().stream()
                .filter(HideSkull.class::isInstance).map(HideSkull.class::cast).toList());
        assertEquals(List.of(new RemoveArmorOffset(true), new RemoveArmorOffset(false)), plan.effects().stream()
                .filter(RemoveArmorOffset.class::isInstance).map(RemoveArmorOffset.class::cast).toList());
        assertEquals(9, plan.size(), "markers and repeated flags are all retained in wire order");
        assertEquals(List.of(new DisableVanilla(10)), plan.disableVanilla());

        var bothTrue = ModernEffectPlan.parse(metadataWithEffects(
                effectObj("HIDE_SKULL", "flag", b(true)), effectObj("REMOVE_ARMOR_OFFSET", "flag", b(true))));
        assertTrue(bothTrue.hideSkull());
        assertTrue(bothTrue.removeArmorOffset());
        assertFalse(bothTrue.removeBedOffset());
        assertFalse(bothTrue.invisGlow());

        var reversed = ModernEffectPlan.parse(metadataWithEffects(
                effectObj("HIDE_SKULL", "flag", b(false)), effectObj("HIDE_SKULL", "flag", b(true))));
        assertTrue(reversed.hideSkull());

        // Wrong field types for flags are reported as JsonBoolean, not coerced.
        assertIllegal("metadata.renderEffects.effects[0].flag must be a JsonBoolean",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("HIDE_SKULL", "flag", n(1)))));
        assertIllegal("metadata.renderEffects.effects[0].flag must be a JsonBoolean",
                () -> ModernEffectPlan.parse(metadataWithEffects(effectObj("REMOVE_ARMOR_OFFSET", "flag", s("true")))));
    }

    // ---------- rootInfo tolerance ----------

    @Test void rootInfoIsTolerantlyParsedButEffectErrorsStillFail() {
        var goodEffect = effectObj("GLOW", "id", n(10));
        var validBinding = json("root", s("HEAD"), "rootClass", s("PLAYER"), "hidden", b(false),
                "disableVanilla", b(false), "pos", vec(0, 0, 0), "rotation", vec(0, 0, 0));
        var invalidNameBinding = json("root", s("NOPE"), "rootClass", s("PLAYER"), "hidden", b(false),
                "disableVanilla", b(false), "pos", vec(0, 0, 0), "rotation", vec(0, 0, 0));
        var rig = skeleton("head");

        var validMeta = json("renderEffects", json("effects", new JsonArray(List.of(goodEffect))),
                "rootInfo", new JsonArray(List.of(validBinding)));
        var withRig = ModernEffectPlan.parse(validMeta, rig);
        assertEquals(List.of(new Glow(10)), withRig.glows());
        assertEquals(1, withRig.rootPlan().size());
        assertTrue(withRig.rootPlan().resolve(0).resolved());
        assertEquals(0, withRig.rootPlan().boneIndex(0));
        var withoutRig = ModernEffectPlan.parse(validMeta);
        assertEquals(withRig.effects(), withoutRig.effects());
        assertEquals(-1, withoutRig.rootPlan().boneIndex(0));
        var doc = new ModelDocument("plan-test", "cpm-modern", rig, List.of(), BonePose.identity(1),
                List.of(), List.of(), validMeta);
        var fromDoc = ModernEffectPlan.parse(doc);
        assertEquals(withRig, fromDoc);
        assertEquals(List.of(new Glow(10)), fromDoc.glows());

        List<JsonValue> malformedRoots = List.of(s("not an array"), n(7), JsonNull.INSTANCE,
                new JsonArray(List.of(n(1))), new JsonArray(List.of(invalidNameBinding)),
                new JsonArray(List.of(validBinding, JsonNull.INSTANCE)));
        for (JsonValue malformed : malformedRoots) {
            var metadata = json("renderEffects", json("effects", new JsonArray(List.of(goodEffect))), "rootInfo", malformed);
            var tolerant = ModernEffectPlan.parse(metadata, rig);
            assertEquals(List.of(new Glow(10)), tolerant.glows(), "effects survive malformed rootInfo: " + malformed);
            assertTrue(tolerant.rootPlan().isEmpty(), "malformed rootInfo degrades to an empty root plan");
            assertTrue(ModernEffectPlan.parse(metadata).rootPlan().isEmpty());

            // Tolerance is limited to rootInfo: a malformed known effect still throws with its own path.
            var invalidEffectMeta = json("renderEffects", json("effects", new JsonArray(List.of(effectObj("GLOW", "id", s("bad"))))), "rootInfo", malformed);
            assertIllegal("metadata.renderEffects.effects[0].id must be a JsonNumber", () -> ModernEffectPlan.parse(invalidEffectMeta, rig));
        }
        // direct rootInfo absence is also empty and never null.
        assertNotNull(ModernEffectPlan.parse(metadataWithEffects(goodEffect)).rootPlan());
    }

    // ---------- defensive copies / immutability ----------

    private static <T> void assertUnmodifiable(List<T> list) {
        assertThrows(UnsupportedOperationException.class, () -> list.clear());
        assertThrows(UnsupportedOperationException.class, () -> list.add(null));
        assertThrows(UnsupportedOperationException.class, () -> list.remove(0));
    }

    @Test void planCollectionsMapsAndNestedListsAreImmutableAndCopiedOnInput() throws Exception {
        var plan = ModernEffectPlan.parse(decodedModel());
        for (var list : List.of(plan.effects(), plan.glows(), plan.scales(), plan.hides(), plan.colors(),
                plan.singleTexture(), plan.perFaceUv(), plan.uvOverflow(), plan.itemRenderers(), plan.extrudes(),
                plan.playerScales(), plan.modelScales(), plan.scalings(), plan.scalingOptions(), plan.copyRules(),
                plan.firstPersonHands(), plan.disableVanilla(), plan.unknown())) {
            assertNotNull(list);
            assertFalse(list.isEmpty());
            assertUnmodifiable(list);
        }
        var faces = plan.perFaceUv().get(0).faces();
        assertThrows(UnsupportedOperationException.class, () -> faces.put("down", new FaceUv(0, 0, 1, 1, 0)));
        assertThrows(UnsupportedOperationException.class, faces::clear);
        assertThrows(UnsupportedOperationException.class, () -> faces.remove("up"));
        assertEquals(3, plan.perFaceUv().get(0).faces().size());
        assertEquals(new FaceUv(1, 2, 3, 4, 1), plan.perFaceUv().get(0).faces().get("up"));

        var options = plan.scalings().get(0).options();
        assertThrows(UnsupportedOperationException.class, () -> options.add(new ScalingOption(1, 1.0)));
        assertThrows(UnsupportedOperationException.class, options::clear);
        assertEquals(3, plan.scalings().get(0).options().size());
        assertThrows(UnsupportedOperationException.class, () -> plan.rootPlan().bindings().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.rootPlan().resolvedRoots().clear());

        // Structures built through constructors also copy their mutable inputs.
        var mutableOptions = new ArrayList<ScalingOption>();
        mutableOptions.add(new ScalingOption(0, 1.0));
        var scaling = new Scaling(mutableOptions);
        mutableOptions.add(new ScalingOption(1, 2.0));
        mutableOptions.set(0, new ScalingOption(2, 3.0));
        mutableOptions.clear();
        assertEquals(List.of(new ScalingOption(0, 1.0)), scaling.options());
        assertUnmodifiable(scaling.options());

        var mutableFaces = new LinkedHashMap<String, FaceUv>();
        mutableFaces.put("West", new FaceUv(9, 10, 11, 12, 3));
        mutableFaces.put("up", new FaceUv(1, 2, 3, 4, 1));
        mutableFaces.put("north", new FaceUv(5, 6, 7, 8, 2));
        var perFace = new PerFaceUv(15, mutableFaces);
        mutableFaces.clear();
        mutableFaces.put("up", new FaceUv(0, 0, 0, 0, 0));
        assertEquals(3, perFace.faces().size());
        assertEquals(List.of("up", "north", "west"), List.copyOf(perFace.faces().keySet()));
        assertEquals(new FaceUv(1, 2, 3, 4, 1), perFace.faces().get("up"));
        assertEquals(new FaceUv(9, 10, 11, 12, 3), perFace.faces().get("west"));
        assertThrows(UnsupportedOperationException.class, () -> perFace.faces().put("down", new FaceUv(0, 0, 1, 1, 0)));
    }

    // ---------- direct record validation ----------

    @Test void directRecordConstructorsRejectInvalidValuesAndCanonicaliseInputs() {
        var zero = new Vec3(0, 0, 0);
        var one = new Vec3(1, 1, 1);
        var transform = new PartTransform(zero, zero, one);
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new Vec3(bad, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> new Vec3(0, bad, 0));
            assertThrows(IllegalArgumentException.class, () -> new Vec3(0, 0, bad));
            assertThrows(IllegalArgumentException.class, () -> new Scale(10, bad, one));
            assertThrows(IllegalArgumentException.class, () -> new PlayerScale(bad, 1, 1));
            assertThrows(IllegalArgumentException.class, () -> new PlayerScale(1, bad, 1));
            assertThrows(IllegalArgumentException.class, () -> new PlayerScale(1, 1, bad));
            assertThrows(IllegalArgumentException.class, () -> new CopyRule(10, 11, 1, bad));
            assertThrows(IllegalArgumentException.class, () -> new ScalingOption(0, bad));
        }
        assertThrows(IllegalArgumentException.class, () -> new PartTransform(null, zero, one));
        assertThrows(IllegalArgumentException.class, () -> new PartTransform(zero, null, one));
        assertThrows(IllegalArgumentException.class, () -> new PartTransform(zero, zero, null));
        assertThrows(IllegalArgumentException.class, () -> new ModelScale(null, zero, one));
        assertThrows(IllegalArgumentException.class, () -> new ModelScale(zero, null, one));
        assertThrows(IllegalArgumentException.class, () -> new ModelScale(zero, zero, null));
        assertThrows(IllegalArgumentException.class, () -> new FirstPersonHand(null, transform));
        assertThrows(IllegalArgumentException.class, () -> new FirstPersonHand(transform, null));
        assertThrows(IllegalArgumentException.class, () -> new UnknownEffect(null));
        assertThrows(IllegalArgumentException.class, () -> new PerFaceUv(10, null));

        // Cube ids must be non-negative; zero itself is a valid id.
        for (Executable call : List.<Executable>of(
                () -> new Glow(-1), () -> new Glow(Integer.MIN_VALUE), () -> new Scale(-1, 1, one),
                () -> new Hide(-1), () -> new Color(-1, 0), () -> new SingleTexture(-1), () -> new Extrude(-1),
                () -> new DisableVanilla(-1), () -> new UvOverflow(-1, 0, 0), () -> new UvOverflow(10, -1, 0),
                () -> new UvOverflow(10, 0, -1))) {
            assertThrows(IllegalArgumentException.class, call);
        }
        assertEquals(0, new Glow(0).id());
        assertEquals(0, new Hide(0).id());

        assertThrows(IllegalArgumentException.class, () -> new Scale(10, 1, null));
        assertThrows(IllegalArgumentException.class, () -> new Color(10, -1));
        assertThrows(IllegalArgumentException.class, () -> new Color(10, 0x1000000));
        assertEquals(0xFFFFFF, new Color(10, 0xFFFFFF).rgb());
        assertEquals(0, new Color(10, 0).rgb());

        assertThrows(IllegalArgumentException.class, () -> new ItemRenderer(-1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new ItemRenderer(10, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ItemRenderer(10, 256, 0));
        assertThrows(IllegalArgumentException.class, () -> new ItemRenderer(10, 0, -129));
        assertThrows(IllegalArgumentException.class, () -> new ItemRenderer(10, 0, 128));
        assertEquals(-128, new ItemRenderer(10, 0, Byte.MIN_VALUE).slotId());
        assertEquals(127, new ItemRenderer(10, 255, Byte.MAX_VALUE).slotId());

        assertThrows(IllegalArgumentException.class, () -> new FaceUv(-1, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new FaceUv(0, -1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new FaceUv(0, 0, -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new FaceUv(0, 0, 0, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new FaceUv(0, 0, 0, 0, -1));
        assertThrows(IllegalArgumentException.class, () -> new FaceUv(0, 0, 0, 0, 4));
        assertEquals(3, new FaceUv(0, 0, 1, 1, 3).rotation());

        assertThrows(IllegalArgumentException.class, () -> new ScalingOption(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ScalingOption(256, 1));
        assertEquals(255, new ScalingOption(255, 0.5).option());

        assertThrows(IllegalArgumentException.class, () -> new CopyRule(-1, 11, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new CopyRule(10, -1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new CopyRule(10, 11, -1, 1));
        assertTrue(new CopyRule(10, 11, 1 << 14, 1.0).hasMultiplier());
        assertFalse(new CopyRule(10, 11, (1 << 14) - 1, 1.0).hasMultiplier());
        assertEquals(0x7FFFFFFF, new CopyRule(10, 11, Integer.MAX_VALUE, 2.0).mask());

        // Constructor-side map validation and case-insensitive direction canonicalisation.
        var face = new FaceUv(0, 0, 1, 1, 0);
        var badDirection = new LinkedHashMap<String, FaceUv>();
        badDirection.put("left", face);
        assertThrows(IllegalArgumentException.class, () -> new PerFaceUv(10, badDirection));
        var nullFace = new LinkedHashMap<String, FaceUv>();
        nullFace.put("up", null);
        assertThrows(IllegalArgumentException.class, () -> new PerFaceUv(10, nullFace));
        var duplicate = new LinkedHashMap<String, FaceUv>();
        duplicate.put("up", face);
        duplicate.put("UP", face);
        assertThrows(IllegalArgumentException.class, () -> new PerFaceUv(10, duplicate));

        assertThrows(IllegalArgumentException.class, () -> new Scaling(null));
        var withNull = new ArrayList<ScalingOption>();
        withNull.add(null);
        assertThrows(IllegalArgumentException.class, () -> new Scaling(withNull));
    }
}
