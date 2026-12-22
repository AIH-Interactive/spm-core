package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernRootPlan;
import dev.spm.core.format.cpm.ModernRootPlan.ResolvedRoot;
import dev.spm.core.format.cpm.ModernRootPlan.RootBinding;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModernRootPlanTest {

    // ---------- synthetic .cpmmodel fixture ----------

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

    /** A framed .cpmmodel with three parentless mesh-less cubes on head (parent 0) and two ROOT_INFO blocks. */
    private static byte[] model() throws IOException {
        var main = new ByteArrayOutputStream();
        var cubes = new ByteArrayOutputStream();
        varint(cubes, 3);
        for (int i = 0; i < 3; i++) {
            cubes.write(0);                  // flags: no mesh, no mirror/scale/extra
            varint(cubes, 0);                // parent 0 = head (modern skeleton root; ROOTS[0] == "head")
            for (int k = 0; k < 3; k++) svarint(cubes, i == 2 ? 682 : 0); // pos in 1/682 pixels
            for (int k = 0; k < 3; k++) i16(cubes, 0); // rotation as signed scaled angles
        }
        byte[] cubeBody = cubes.toByteArray();
        main.write(21); varint(main, cubeBody.length); main.write(cubeBody);

        // ROOT_INFO: player HEAD, hidden=true, no transform, no create.
        block(main, 22, new byte[]{1, 0});

        // ROOT_INFO: model ARMOR_HELMET (ordinal 3), flags = ROOT_MODEL|ROOT_TRANSFORM|ROOT_CREATE|ROOT_DISABLE_VANILLA = 30.
        var root = new ByteArrayOutputStream();
        root.write(30); root.write(3);
        // pos: three varVec3 signed values in 1/682 units: 1, -2, 3 pixels -> 682, -1364, 2046
        svarint(root, 682); svarint(root, -1364); svarint(root, 2046);
        // rotation: angle u16 = 65535/4 -> pi/2 on x, 0 on y, 65535/2 -> pi on z
        i16(root, 65535 / 4); i16(root, 0); i16(root, 65535 / 2);
        varint(root, 12);                // createFrom cube id 12 -> cube/2
        block(main, 22, root.toByteArray());

        main.write(0); main.write(0);
        byte[] payload = framed(main.toByteArray());
        var out = new ByteArrayOutputStream();
        out.write(0); out.write(0); varint(out, payload.length); out.write(payload); out.write(0); out.write(0);
        return framed(out.toByteArray());
    }

    private static ModelDocument importModel(byte[] bytes, String fileName) throws Exception {
        var budget = new ResourceBudget(8 << 20);
        var source = new ModelSource("binary", new ResourceKey(fileName), key -> new ByteArrayInputStream(bytes));
        try (var result = new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(), budget, new CancellationToken()))) {
            return result.models().get(0).asset().document();
        }
    }

    // ---------- JSON helpers for direct unit cases ----------

    private static JsonArray vec(double... values) {
        var items = new ArrayList<JsonValue>(values.length);
        for (double v : values) items.add(new JsonNumber(v));
        return new JsonArray(items);
    }

    private static JsonArray vecOf(JsonValue... values) {
        return new JsonArray(Arrays.asList(values));
    }

    private static Map<String, JsonValue> fields(String root, String rootClass, boolean hidden, boolean disableVanilla,
                                                 JsonArray pos, JsonArray rotation, Integer createFrom) {
        var fields = new LinkedHashMap<String, JsonValue>();
        if (root != null) fields.put("root", new JsonString(root));
        if (rootClass != null) fields.put("rootClass", new JsonString(rootClass));
        fields.put("hidden", new JsonBoolean(hidden));
        fields.put("disableVanilla", new JsonBoolean(disableVanilla));
        if (pos != null) fields.put("pos", pos);
        if (rotation != null) fields.put("rotation", rotation);
        if (createFrom != null) fields.put("createFrom", new JsonNumber(createFrom));
        return fields;
    }

    private static JsonObject binding(String root, String rootClass, boolean hidden, boolean disableVanilla,
                                      double[] pos, double[] rotation, Integer createFrom) {
        return new JsonObject(fields(root, rootClass, hidden, disableVanilla, vec(pos), vec(rotation), createFrom));
    }

    private static JsonObject ordinary(String root, String rootClass) {
        return binding(root, rootClass, false, false, new double[3], new double[3], null);
    }

    private static JsonObject metadataOf(JsonValue rootInfo) {
        return new JsonObject(Map.of("rootInfo", rootInfo));
    }

    private static Skeleton skeleton(String... names) {
        int[] parents = new int[names.length];
        Arrays.fill(parents, -1);
        float[] pivots = new float[names.length * 3];
        return new Skeleton(List.of(names), parents, pivots);
    }

    // ---------- tests ----------

    @Test void decodedCpmmodelRootInfoBecomesResolvablePlan() throws Exception {
        var doc = importModel(model(), "roots.cpmmodel");
        assertEquals("cpm-modern", doc.sourceFormat());
        var rig = doc.skeleton();
        int head = rig.names().indexOf("head");
        int cube2 = rig.names().indexOf("cube/2");
        assertTrue(head >= 0, "head bone should exist: " + rig.names());
        assertTrue(cube2 >= 0, "cube/2 bone should exist: " + rig.names());
        assertEquals("head", rig.names().get(rig.parent(cube2)), "cube/2 is parented to head");

        var plan = ModernRootPlan.parse(doc);
        assertEquals(2, plan.size());
        assertFalse(plan.isEmpty());
        assertEquals(2, plan.bindings().size(), "declaration order retained");
        assertEquals(plan.bindings(), plan.resolvedRoots().stream().map(ResolvedRoot::binding).toList());

        var headBinding = plan.bindings().get(0);
        assertEquals("HEAD", headBinding.root());
        assertEquals("PLAYER", headBinding.rootClass());
        assertTrue(headBinding.hidden());
        assertFalse(headBinding.disableVanilla());
        assertArrayEquals(new double[]{0, 0, 0}, headBinding.pos(), 0d);
        assertArrayEquals(new double[]{0, 0, 0}, headBinding.rotation(), 0d);
        assertEquals(ModernRootPlan.NO_CREATE_FROM, headBinding.createFrom());
        assertFalse(headBinding.isCopy());
        var headResolved = plan.resolve(0);
        assertEquals(headBinding, headResolved.binding());
        assertEquals(head, headResolved.boneIndex());
        assertFalse(headResolved.cubeRoot());
        assertEquals(-1, headResolved.promotedCubeBoneIndex());
        assertTrue(headResolved.resolved());
        assertEquals(head, plan.boneIndex(0));
        assertEquals(-1, plan.promotedCubeBoneIndex(0));

        var helmetBinding = plan.bindings().get(1);
        assertEquals("ARMOR_HELMET", helmetBinding.root());
        assertEquals("ROOT_MODEL", helmetBinding.rootClass());
        assertFalse(helmetBinding.hidden());
        assertTrue(helmetBinding.disableVanilla());
        // Decoder output is preserved without any unit or axis conversion: pixels and radians.
        assertArrayEquals(new double[]{1, -2, 3}, helmetBinding.pos(), 1e-9);
        assertEquals(1, helmetBinding.pos(0), 1e-9);
        assertEquals(-2, helmetBinding.pos(1), 1e-9);
        assertEquals(3, helmetBinding.pos(2), 1e-9);
        assertArrayEquals(new double[]{Math.PI / 2, 0, Math.PI}, helmetBinding.rotation(), 1e-4);
        assertEquals(Math.PI / 2, helmetBinding.rotation(0), 1e-4);
        assertEquals(Math.PI, helmetBinding.rotation(2), 1e-4);
        assertEquals(12, helmetBinding.createFrom());
        assertTrue(helmetBinding.isCopy());
        var helmetResolved = plan.resolve(1);
        assertEquals(-1, helmetResolved.boneIndex(), "a copy root does not bind to an existing mapped root bone");
        assertTrue(helmetResolved.cubeRoot());
        assertEquals(cube2, helmetResolved.promotedCubeBoneIndex());
        assertTrue(helmetResolved.resolved());
        assertEquals(cube2, plan.promotedCubeBoneIndex(1));

        // Same plan from the raw metadata alone (no skeleton -> metadata retained, indices unresolved).
        var withoutSkeleton = ModernRootPlan.parse(doc.metadata());
        assertEquals(plan.bindings(), withoutSkeleton.bindings());
        assertEquals(-1, withoutSkeleton.boneIndex(0));
        assertTrue(withoutSkeleton.resolve(1).cubeRoot());
        assertEquals(-1, withoutSkeleton.promotedCubeBoneIndex(1));
        assertEquals(plan, ModernRootPlan.parse(doc.metadata(), doc.skeleton()));
        assertEquals(plan, ModernRootPlan.parse(doc));
        assertThrows(IndexOutOfBoundsException.class, () -> plan.resolve(2));
        assertThrows(IndexOutOfBoundsException.class, () -> plan.boneIndex(-1));
    }

    @Test void playerRootsMapToModernBonesAndRootModelsMatchByNameCaseInsensitively() {
        var rig = skeleton("head", "body", "left_arm", "right_arm", "left_leg", "right_leg", "custom",
                "cape", "elytra_left", "ARMOR_HELMET");
        List<JsonValue> entries = new ArrayList<>();
        var playerNames = List.of("head", "Body", "left_arm", "RIGHT_ARM", "left_leg", "right_leg", "Custom_Part");
        var boneNames = List.of("head", "body", "left_arm", "right_arm", "left_leg", "right_leg", "custom");
        for (int i = 0; i < playerNames.size(); i++) {
            entries.add(new JsonObject(fields(playerNames.get(i), i % 2 == 0 ? "player" : "PLAYER",
                    i % 2 == 1, i % 2 == 0, vec(new double[3]), vec(new double[3]), null)));
        }
        entries.add(ordinary("cape", "ROOT_MODEL"));           // value lower-case, skeleton lower-case
        entries.add(ordinary("ELYTRA_LEFT", "root_model"));    // value upper, skeleton lower
        entries.add(ordinary("ARMOR_HELMET", "ROOT_MODEL"));   // exact-case match
        entries.add(ordinary("ELYTRA_RIGHT", "ROOT_MODEL"));   // no such bone anywhere
        var plan = ModernRootPlan.parse(metadataOf(new JsonArray(entries)), rig);
        assertEquals(entries.size(), plan.size());
        for (int i = 0; i < playerNames.size(); i++) {
            var b = plan.bindings().get(i);
            assertEquals(playerNames.get(i).toUpperCase(Locale.ROOT), b.root());
            assertEquals("PLAYER", b.rootClass());
            assertEquals(i % 2 == 1, b.hidden());
            assertEquals(i % 2 == 0, b.disableVanilla());
            var r = plan.resolve(i);
            assertEquals(boneNames.get(i), rig.names().get(r.boneIndex()));
            assertEquals(rig.names().indexOf(boneNames.get(i)), r.boneIndex());
            // RootBinding guards prevent invalid values; confirm no non-message surprises here.
            assertFalse(r.cubeRoot());
            assertEquals(-1, r.promotedCubeBoneIndex());
            assertEquals(ModernRootPlan.NO_CREATE_FROM, b.createFrom());
            assertTrue(r.resolved());
        }
        int base = playerNames.size();
        assertEquals("CAPE", plan.bindings().get(base).root());
        assertEquals(rig.names().indexOf("cape"), plan.boneIndex(base));
        assertEquals("ELYTRA_LEFT", plan.bindings().get(base + 1).root());
        assertEquals(rig.names().indexOf("elytra_left"), plan.boneIndex(base + 1));
        assertEquals("ARMOR_HELMET", plan.bindings().get(base + 2).root());
        assertEquals(rig.names().indexOf("ARMOR_HELMET"), plan.boneIndex(base + 2));
        assertEquals("ELYTRA_RIGHT", plan.bindings().get(base + 3).root());
        assertEquals(-1, plan.boneIndex(base + 3));
        assertFalse(plan.resolve(base + 3).resolved(), "missing root-model bone keeps metadata only");
        for (int i = base; i < plan.size(); i++) {
            assertFalse(plan.resolve(i).cubeRoot());
            assertEquals(-1, plan.resolve(i).promotedCubeBoneIndex());
        }
    }

    @Test void copyBindingsResolveExistingCubeBonesAndUnknownOnesStayNegative() {
        var rig = skeleton("head", "cube/0", "cube/2");
        List<JsonValue> entries = List.of(
                binding("ARMOR_HELMET", "ROOT_MODEL", true, true, new double[]{1, -2, 3}, new double[]{0.1, 0.2, 0.3}, 12),
                binding("BODY", "PLAYER", false, false, new double[3], new double[3], 10),
                binding("CAPE", "ROOT_MODEL", false, false, new double[3], new double[3], 11),
                binding("ARMOR_BODY", "ROOT_MODEL", false, true, new double[3], new double[3], 99),
                binding("ARMOR_LEFT_FOOT", "ROOT_MODEL", true, false, new double[3], new double[3], 5),
                binding("HEAD", "PLAYER", true, false, new double[3], new double[3], 0),
                ordinary("LEFT_ARM", "PLAYER"));
        var plan = ModernRootPlan.parse(metadataOf(new JsonArray(entries)), rig);
        assertEquals(7, plan.size());

        var helmet = plan.resolve(0);
        assertTrue(helmet.cubeRoot());
        assertFalse(helmet.resolved() && helmet.boneIndex() >= 0);
        assertEquals(-1, helmet.boneIndex());
        assertEquals(rig.names().indexOf("cube/2"), helmet.promotedCubeBoneIndex());
        assertEquals(2, helmet.promotedCubeBoneIndex());
        assertEquals(12, helmet.binding().createFrom());
        assertTrue(helmet.binding().isCopy());
        assertTrue(helmet.binding().hidden());
        assertTrue(helmet.binding().disableVanilla());
        // Roots stay as authored (all top-level here): this is plan data only, the host re-attaches the promoted cube.
        assertEquals(-1, rig.parent(helmet.promotedCubeBoneIndex()));

        var body = plan.resolve(1);
        assertTrue(body.cubeRoot());
        assertEquals(-1, body.boneIndex());
        assertEquals(rig.names().indexOf("cube/0"), body.promotedCubeBoneIndex());
        assertEquals(1, body.promotedCubeBoneIndex());
        assertEquals(-1, rig.parent(body.promotedCubeBoneIndex()));

        var missingCube1 = plan.resolve(2);
        assertTrue(missingCube1.cubeRoot());
        assertEquals(-1, missingCube1.boneIndex());
        assertEquals(-1, missingCube1.promotedCubeBoneIndex());
        assertFalse(missingCube1.resolved(), "cube/1 is absent from this skeleton");

        var missingCube89 = plan.resolve(3);
        assertTrue(missingCube89.cubeRoot());
        assertEquals(-1, missingCube89.boneIndex());
        assertEquals(-1, missingCube89.promotedCubeBoneIndex());
        assertFalse(missingCube89.resolved(), "unknown cube id keeps a cube-root declaration");

        var belowFirstCube = plan.resolve(4);
        assertTrue(belowFirstCube.cubeRoot());
        assertEquals(-1, belowFirstCube.promotedCubeBoneIndex(), "ids below 10 have no cube bone");

        var zeroSentinel = plan.resolve(5);
        assertFalse(zeroSentinel.cubeRoot(), "createFrom=0 is the ordinary-root sentinel");
        assertEquals(rig.names().indexOf("head"), zeroSentinel.boneIndex());
        assertEquals(-1, zeroSentinel.promotedCubeBoneIndex());
        assertFalse(zeroSentinel.binding().isCopy());

        var omittedSentinel = plan.resolve(6);
        assertFalse(omittedSentinel.cubeRoot());
        assertEquals(-1, omittedSentinel.boneIndex(), "left_arm is absent from the skeleton");
        assertEquals(-1, omittedSentinel.promotedCubeBoneIndex());
        assertEquals(ModernRootPlan.NO_CREATE_FROM, omittedSentinel.binding().createFrom());
        assertFalse(omittedSentinel.resolved());

        // Without a skeleton the binding kinds remain visible, every index is -1.
        var bare = ModernRootPlan.parse(metadataOf(new JsonArray(entries)));
        assertEquals(plan.bindings(), bare.bindings());
        for (int i = 0; i < bare.size(); i++) {
            assertEquals(-1, bare.boneIndex(i));
            assertEquals(-1, bare.promotedCubeBoneIndex(i));
            assertEquals(plan.resolve(i).cubeRoot(), bare.resolve(i).cubeRoot());
        }
    }

    @Test void missingOrEmptyRootInfoProducesEmptyPlan() {
        var rig = skeleton("head", "cube/0");
        var noKey = new JsonObject(Map.of("name", new JsonString("plain")));
        var fromDoc = new ModelDocument("m", "synthetic", rig, List.of(), BonePose.identity(rig.boneCount()),
                List.of(), List.of(), noKey);
        for (var plan : List.of(ModernRootPlan.parse(fromDoc), ModernRootPlan.parse(noKey),
                ModernRootPlan.parse(noKey, rig), ModernRootPlan.parse(metadataOf(new JsonArray(List.of())), rig))) {
            assertTrue(plan.isEmpty());
            assertEquals(0, plan.size());
            assertTrue(plan.bindings().isEmpty());
            assertTrue(plan.resolvedRoots().isEmpty());
            assertEquals(ModernRootPlan.parse(noKey), plan);
            assertThrows(IndexOutOfBoundsException.class, () -> plan.resolve(0));
            assertThrows(UnsupportedOperationException.class, () -> plan.bindings().add(ordinaryBinding()));
        }
        var emptyPlan = ModernRootPlan.parse(noKey);
        assertThrows(UnsupportedOperationException.class, () -> emptyPlan.resolvedRoots().clear());
    }

    private static RootBinding ordinaryBinding() {
        return new RootBinding("HEAD", "PLAYER", false, false, new double[3], new double[3], 0);
    }

    @Test void malformedMetadataAndEntriesFailWithClearMessages() {
        assertIllegal("metadata must not be null", () -> ModernRootPlan.parse((JsonObject) null));
        assertIllegal("document must not be null", () -> ModernRootPlan.parse((ModelDocument) null));
        assertIllegal("metadata.rootInfo must be a JsonArray",
                () -> ModernRootPlan.parse(metadataOf(new JsonString("nope"))));
        assertIllegal("metadata.rootInfo must be a JsonArray",
                () -> ModernRootPlan.parse(metadataOf(JsonNull.INSTANCE), skeleton("head")));
        assertIllegal("metadata.rootInfo[0] must be a JsonObject",
                () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonString("x"))))));
        assertIllegal("metadata.rootInfo[0] must be a JsonObject",
                () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(JsonNull.INSTANCE)))));

        // Missing required fields.
        for (var field : List.of("root", "rootClass", "hidden", "disableVanilla", "pos", "rotation")) {
            var fields = fields("HEAD", "PLAYER", false, false, vec(new double[3]), vec(new double[3]), null);
            fields.remove(field);
            assertIllegal("metadata.rootInfo[0]." + field + " is required",
                    () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(fields))))));
        }

        // Wrong JSON types for required fields.
        var wrongTypes = new LinkedHashMap<String, String>();
        wrongTypes.put("root", "metadata.rootInfo[0].root must be a JsonString");
        wrongTypes.put("rootClass", "metadata.rootInfo[0].rootClass must be a JsonString");
        wrongTypes.put("hidden", "metadata.rootInfo[0].hidden must be a JsonBoolean");
        wrongTypes.put("disableVanilla", "metadata.rootInfo[0].disableVanilla must be a JsonBoolean");
        wrongTypes.put("pos", "metadata.rootInfo[0].pos must be a JsonArray");
        wrongTypes.put("rotation", "metadata.rootInfo[0].rotation must be a JsonArray");
        var replacement = new LinkedHashMap<String, JsonValue>();
        replacement.put("root", new JsonNumber(1));
        replacement.put("rootClass", new JsonBoolean(true));
        replacement.put("hidden", new JsonString("true"));
        replacement.put("disableVanilla", new JsonNumber(1));
        replacement.put("pos", new JsonString("0,0,0"));
        replacement.put("rotation", new JsonNumber(0));
        for (var entry : wrongTypes.entrySet()) {
            var fields = fields("HEAD", "PLAYER", false, false, vec(new double[3]), vec(new double[3]), null);
            fields.put(entry.getKey(), replacement.get(entry.getKey()));
            assertIllegal(entry.getValue(),
                    () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(fields))))));
        }

        // Vector shape and element types.
        for (String field : List.of("pos", "rotation")) {
            for (int length : new int[]{0, 2, 4}) {
                double[] values = new double[length];
                var fields = fields("HEAD", "PLAYER", false, false,
                        vec(new double[]{1, 2, 3}), vec(new double[]{1, 2, 3}), null);
                fields.put(field, vec(values));
                assertIllegal("metadata.rootInfo[0]." + field + " must contain exactly 3 components, got " + length,
                        () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(fields))))));
            }
            var fields = fields("HEAD", "PLAYER", false, false, vec(new double[]{1, 2, 3}), vec(new double[]{1, 2, 3}), null);
            fields.put(field, vecOf(new JsonNumber(1), new JsonString("2"), new JsonNumber(3)));
            assertIllegal("metadata.rootInfo[0]." + field + "[1] must be a JsonNumber",
                    () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(fields))))));
            var nullFields = fields("HEAD", "PLAYER", false, false, vec(new double[]{1, 2, 3}), vec(new double[]{1, 2, 3}), null);
            nullFields.put(field, JsonNull.INSTANCE);
            assertIllegal("metadata.rootInfo[0]." + field + " must be a JsonArray",
                    () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(nullFields))))));
        }

        // createFrom type and range.
        var stringCreate = fields("HEAD", "PLAYER", false, false, vec(new double[3]), vec(new double[3]), null);
        stringCreate.put("createFrom", new JsonString("12"));
        assertIllegal("metadata.rootInfo[0].createFrom must be an integer JsonNumber when present",
                () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(stringCreate))))));
        var nullCreate = fields("HEAD", "PLAYER", false, false, vec(new double[3]), vec(new double[3]), null);
        nullCreate.put("createFrom", JsonNull.INSTANCE);
        assertIllegal("metadata.rootInfo[0].createFrom must be an integer JsonNumber when present",
                () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(nullCreate))))));
        for (double bad : new double[]{-1, -10, 12.5, 1e20}) {
            var fields = fields("HEAD", "PLAYER", false, false, vec(new double[3]), vec(new double[3]), null);
            fields.put("createFrom", new JsonNumber(bad));
            assertIllegal("metadata.rootInfo[0].createFrom must be a non-negative 32-bit integer",
                    () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(fields))))));
        }

        // Root class / name validation and path prefix for nested entries.
        var badClass = fields("HEAD", "VANILLA", false, false, vec(new double[3]), vec(new double[3]), null);
        assertIllegal("metadata.rootInfo[0]: rootClass must be PLAYER or ROOT_MODEL, got 'VANILLA'",
                () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(badClass))))));
        for (String[] pair : new String[][]{{"ARMOR_CHESTPLATE", "ROOT_MODEL"}, {"CAPE", "PLAYER"}, {"HEAD", "ROOT_MODEL"}, {"", "PLAYER"}}) {
            var fields = fields(pair[0], pair[1], false, false, vec(new double[3]), vec(new double[3]), null);
            assertIllegal("metadata.rootInfo[0]: root", () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(new JsonObject(fields))))));
        }
        var good = ordinary("HEAD", "PLAYER");
        var goodTwo = ordinary("CAPE", "ROOT_MODEL");
        var badThird = new JsonObject(fields("NOPE", "PLAYER", false, false, vec(new double[3]), vec(new double[3]), null));
        assertIllegal("metadata.rootInfo[2]: root 'NOPE' is not one of the PLAYER roots",
                () -> ModernRootPlan.parse(metadataOf(new JsonArray(List.of(good, goodTwo, badThird)))));
    }

    private static void assertIllegal(String messagePrefix, org.junit.jupiter.api.function.Executable call) {
        var error = assertThrows(IllegalArgumentException.class, call);
        assertNotNull(error.getMessage(), "exception should carry a clear message");
        assertTrue(error.getMessage().startsWith(messagePrefix),
                "message should start with [" + messagePrefix + "] but was [" + error.getMessage() + "]");
    }

    @Test void rootBindingIsImmutableAndRejectsBadValues() {
        double[] pos = {1, -2, 3};
        double[] rot = {Math.PI / 2, 0, Math.PI};
        var binding = new RootBinding("head", "player", true, true, pos, rot, 12);
        assertEquals("HEAD", binding.root());
        assertEquals("PLAYER", binding.rootClass());
        assertTrue(binding.hidden());
        assertTrue(binding.disableVanilla());
        assertEquals(12, binding.createFrom());
        assertTrue(binding.isCopy());

        // Input arrays are copied at construction: later external mutation has no effect.
        pos[0] = 100;
        rot[2] = -100;
        assertArrayEquals(new double[]{1, -2, 3}, binding.pos(), 0d);
        assertArrayEquals(new double[]{Math.PI / 2, 0, Math.PI}, binding.rotation(), 0d);

        // Accessors return defensive copies: mutating the result has no effect on the record.
        double[] leakedPos = binding.pos();
        double[] leakedRot = binding.rotation();
        leakedPos[1] = 99;
        leakedRot[0] = 99;
        assertArrayEquals(new double[]{1, -2, 3}, binding.pos(), 0d);
        assertArrayEquals(new double[]{Math.PI / 2, 0, Math.PI}, binding.rotation(), 0d);
        assertEquals(-2, binding.pos(1), 0d);
        assertEquals(Math.PI, binding.rotation(2), 0d);
        assertThrows(IndexOutOfBoundsException.class, () -> binding.pos(3));
        assertThrows(IndexOutOfBoundsException.class, () -> binding.rotation(-1));

        // Records with arrays compare by content and hash consistently.
        var same = new RootBinding("HEAD", "PLAYER", true, true, new double[]{1, -2, 3}, new double[]{Math.PI / 2, 0, Math.PI}, 12);
        var different = new RootBinding("HEAD", "PLAYER", true, true, new double[]{1, -2, 4}, new double[]{Math.PI / 2, 0, Math.PI}, 12);
        assertEquals(binding, same);
        assertEquals(binding.hashCode(), same.hashCode());
        assertNotEquals(binding, different);
        assertNotEquals(binding, new RootBinding("HEAD", "PLAYER", false, true, new double[]{1, -2, 3}, new double[]{Math.PI / 2, 0, Math.PI}, 12));
        assertNotEquals(binding, new RootBinding("HEAD", "PLAYER", true, true, new double[]{1, -2, 3}, new double[]{Math.PI / 2, 0, Math.PI}, 13));
        assertTrue(binding.toString().contains("HEAD"));

        // Constructor validation for direct callers.
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new RootBinding("HEAD", "PLAYER", false, false, new double[]{bad, 0, 0}, new double[3], 0));
            assertThrows(IllegalArgumentException.class,
                    () -> new RootBinding("HEAD", "PLAYER", false, false, new double[3], new double[]{0, 0, bad}, 0));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("HEAD", "PLAYER", false, false, null, new double[3], 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("HEAD", "PLAYER", false, false, new double[3], null, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("HEAD", "PLAYER", false, false, new double[]{1, 2}, new double[3], 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("HEAD", "PLAYER", false, false, new double[3], new double[]{1, 2, 3, 4}, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("HEAD", "PLAYER", false, false, new double[3], new double[3], -1));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding(null, "PLAYER", false, false, new double[3], new double[3], 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("HEAD", null, false, false, new double[3], new double[3], 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("HEAD", "OTHER", false, false, new double[3], new double[3], 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RootBinding("CAPE", "PLAYER", false, false, new double[3], new double[3], 0));

        // Non-finite values cannot even be represented as JsonNumber, so JSON parsing never sees them.
        assertThrows(IllegalArgumentException.class, () -> new JsonNumber(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new JsonNumber(Double.POSITIVE_INFINITY));

        // ResolvedRoot invariants guard hand-built values too.
        var ordinary = new RootBinding("HEAD", "PLAYER", false, false, new double[3], new double[3], 0);
        assertThrows(IllegalArgumentException.class, () -> new ResolvedRoot(null, 0, false, -1));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedRoot(ordinary, -2, false, -1));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedRoot(ordinary, 0, true, -1));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedRoot(ordinary, 0, false, 2));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedRoot(binding, 0, true, 2));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedRoot(binding, -1, false, -1));
        assertFalse(new ResolvedRoot(binding, -1, true, -1).resolved());
        assertTrue(new ResolvedRoot(binding, -1, true, 2).resolved());
    }
}
