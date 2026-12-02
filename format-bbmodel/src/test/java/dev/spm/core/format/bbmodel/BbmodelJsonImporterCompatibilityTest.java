package dev.spm.core.format.bbmodel;

import dev.spm.core.api.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Compatibility contract for the downgrade paths a Host needs when it stops converting projects
 * itself: every Blockbench version from 4.0 up, thin outliners, non-unit scales, orphan elements and
 * the field shapes real exporters leave behind must import, and each of those decisions must be
 * visible in the diagnostics rather than silently applied.
 */
final class BbmodelJsonImporterCompatibilityTest {
    private static final String CUBE =
            "{\"name\":\"cube\",\"type\":\"cube\",\"uuid\":\"u1\",\"from\":[0,0,0],\"to\":[16,16,16],"
                    + "\"origin\":[0,0,0],\"faces\":{\"east\":{\"uv\":[0,0,16,16],\"texture\":0}}}";

    private static String project(String version, String elements, String outliner, String extras) {
        return "{\"meta\":{\"format_version\":\"" + version + "\",\"model_format\":\"free\"},\"name\":\"unit\","
                + "\"resolution\":{\"width\":64,\"height\":32},\"elements\":[" + elements + "],"
                + "\"outliner\":" + outliner + extras + "}";
    }

    private static ResourceBudget budget() { return new ResourceBudget(64L << 20); }
    private static DecodePolicy policy() { return DecodePolicy.conservative(); }
    private static CancellationToken token() { return new CancellationToken(); }

    private static ModelDocument read(String source, List<BbmodelDiagnostic> diagnostics) throws IOException {
        return BbmodelJsonImporter.importJson(source.getBytes(StandardCharsets.UTF_8), policy(), budget(), token(),
                BbmodelJsonImporter.RotationOrder.ZYX, diagnostics);
    }
    private static ModelDocument read(String source) throws IOException {
        return read(source, null);
    }
    private static boolean reported(List<BbmodelDiagnostic> diagnostics, String code) {
        return diagnostics.stream().anyMatch(diagnostic -> diagnostic.code().equals(code));
    }

    @Test void everyVersionFromFourZeroUpwardsImportsAndNamesItsDowngrade() throws Exception {
        for (String version : List.of("4.0", "4.5", "4.9", "4.10", "5.0")) {
            var diagnostics = new ArrayList<BbmodelDiagnostic>();
            var model = read(project(version, CUBE, "[\"u1\"]", ""), diagnostics);
            assertEquals(1, model.meshes().size(), version);
            assertEquals(1, model.skeleton().boneCount(), version);
            boolean legacy = version.equals("4.0") || version.equals("4.5");
            assertEquals(legacy, reported(diagnostics, BbmodelDiagnostic.VERSION_DOWNGRADE),
                    version + " must report the legacy path exactly when it takes it");
        }
        // A version newer than the implemented semantics keeps importing under the newest rules.
        var future = new ArrayList<BbmodelDiagnostic>();
        assertEquals(1, read(project("99.0", CUBE, "[\"u1\"]", ""), future).meshes().size());
        assertTrue(reported(future, BbmodelDiagnostic.VERSION_DOWNGRADE), "an unknown-newer version is a downgrade");
        // An unreadable version is not a reason to reject a project a Host can draw.
        var unreadable = new ArrayList<BbmodelDiagnostic>();
        assertEquals(1, read(project("banana", CUBE, "[\"u1\"]", ""), unreadable).meshes().size());
        assertTrue(reported(unreadable, BbmodelDiagnostic.VERSION_DOWNGRADE));
        // Pre-4.0 layout is a different file format, not a capability gap.
        assertThrows(IOException.class, () -> read(project("3.8", CUBE, "[\"u1\"]", "")));
    }

    @Test void meshAndUnknownElementTypesBecomeTransformOnlyBones() throws Exception {
        String mesh = "{\"name\":\"hair\",\"type\":\"mesh\",\"uuid\":\"u1\",\"origin\":[0,0,0]}";
        var diagnostics = new ArrayList<BbmodelDiagnostic>();
        var model = read(project("4.10", mesh, "[\"u1\"]", ""), diagnostics);
        assertEquals(List.of("hair"), model.skeleton().names());
        assertEquals(0, model.meshes().size(), "a mesh element has no cube geometry to synthesize");
        assertTrue(reported(diagnostics, BbmodelDiagnostic.ELEMENT_DEGRADED));
        var unknown = new ArrayList<BbmodelDiagnostic>();
        var nullObject = "{\"name\":\"pivot\",\"type\":\"null_object\",\"uuid\":\"u1\"}";
        assertEquals(1, read(project("4.10", nullObject, "[\"u1\"]", ""), unknown).skeleton().boneCount());
        assertTrue(reported(unknown, BbmodelDiagnostic.ELEMENT_DEGRADED));
    }

    @Test void nonUnitNodeScaleReachesTheBindPoseInsteadOfFailing() throws Exception {
        String outliner = "[{\"uuid\":\"g\",\"name\":\"hair\",\"origin\":[16,0,0],\"scale\":[2,1,0.5],\"children\":[\"u1\"]}]";
        var model = read(project("4.10", CUBE, outliner, ""));
        assertEquals("hair", model.skeleton().names().get(0));
        assertArrayEquals(new float[] {2,1,0.5f}, java.util.Arrays.copyOf(model.bindPose().scales(),3));
        assertArrayEquals(new float[] {1,1,1}, java.util.Arrays.copyOfRange(model.bindPose().scales(),3,6));
    }

    @Test void rescaleCubesKeepTheirAuthoredBoxAndUVs() throws Exception {
        var diagnostics = new ArrayList<BbmodelDiagnostic>();
        var plain = read(project("4.10", CUBE, "[\"u1\"]", ""));
        var rescaled = read(project("4.10", CUBE.replace("\"type\":\"cube\"", "\"type\":\"cube\",\"rescale\":true"),
                "[\"u1\"]", ""), diagnostics);
        assertArrayEquals(plain.meshes().get(0).vertices().positions(),
                rescaled.meshes().get(0).vertices().positions(), "the box is authored, not recomputed from the flag");
        assertArrayEquals(plain.meshes().get(0).uvs(), rescaled.meshes().get(0).uvs(), 0f);
        assertTrue(reported(diagnostics, BbmodelDiagnostic.CUBE_RESCALE_IGNORED));
    }

    @Test void elementsMissingFromTheOutlinerAttachToTheRootBone() throws Exception {
        var diagnostics = new ArrayList<BbmodelDiagnostic>();
        var model = read(project("4.10", CUBE, "[]", ""), diagnostics);
        assertEquals(1, model.skeleton().boneCount());
        assertEquals(-1, model.skeleton().parent(0));
        assertEquals(1, model.meshes().size(), "the orphan still draws");
        assertTrue(reported(diagnostics, BbmodelDiagnostic.ORPHAN_ATTACHED));
        // A missing outliner is the same situation, and only the elements are recoverable there.
        var noOutliner = new ArrayList<BbmodelDiagnostic>();
        String source = "{\"meta\":{\"format_version\":\"4.10\",\"model_format\":\"free\"},\"name\":\"unit\","
                + "\"resolution\":{\"width\":16,\"height\":16},\"elements\":[" + CUBE + "],"
                + "\"groups\":[{\"uuid\":\"g\",\"name\":\"Body\"}]}";
        assertEquals(1, read(source, noOutliner).skeleton().boneCount());
        assertTrue(reported(noOutliner, BbmodelDiagnostic.GROUP_UNPLACED));
    }

    @Test void scalarRotationsAndDegradedFieldsNeverFailTheProject() throws Exception {
        var diagnostics = new ArrayList<BbmodelDiagnostic>();
        String rotated = CUBE.replace("\"origin\":[0,0,0]", "\"origin\":[0,0,0],\"rotation\":90");
        var model = read(project("4.10", rotated, "[\"u1\"]", ""), diagnostics);
        assertArrayEquals(new float[] {0,0,(float) (Math.PI / 2)},
                java.util.Arrays.copyOf(model.bindPose().rotations(),3));
        assertTrue(reported(diagnostics, BbmodelDiagnostic.FIELD_NORMALIZED), "the scalar expansion is reported");

        // A texture with null dimensions and object/blank paths is archived, not rejected.
        String textures = ",\"textures\":[{\"uuid\":\"tex\",\"width\":null,\"height\":null,"
                + "\"uv_width\":null,\"uv_height\":null,\"relative_path\":{\"legacy\":true}},"
                + "{\"uuid\":\"tex2\",\"relative_path\":null,\"path\":null}]";
        var materialModel = read(project("4.10", CUBE, "[\"u1\"]", textures), diagnostics);
        assertEquals(64, materialModel.materials().get(1).textureWidth());
        assertEquals(32, materialModel.materials().get(1).textureHeight());
        assertTrue(materialModel.materials().get(1).resources().isEmpty());

        // A non-numeric face rotation keeps the unturned mapping.
        String odd = CUBE.replace("\"uv\":[0,0,16,16]", "\"uv\":[0,0,16,16],\"rotation\":{\"legacy\":45}");
        var plain = read(project("4.10", CUBE, "[\"u1\"]", ""));
        var degraded = read(project("4.10", odd, "[\"u1\"]", ""), diagnostics);
        assertArrayEquals(plain.meshes().get(0).uvs(), degraded.meshes().get(0).uvs(), 0f);
        assertTrue(reported(diagnostics, BbmodelDiagnostic.FIELD_DEFAULTED));
    }

    @Test void thinOutlinerGroupsRecoverTheirFieldsFromGroupsArrayOnLegacyVersions() throws Exception {
        for (String version : List.of("4.9", "4.10", "5.0")) {
            String outliner = "[{\"uuid\":\"g\",\"children\":[\"u1\"]}]";
            String groups = ",\"groups\":[{\"uuid\":\"g\",\"name\":\"Body\",\"origin\":[16,0,0],\"rotation\":[0,0,90]}]";
            var model = read(project(version, CUBE, outliner, groups));
            assertEquals("Body", model.skeleton().names().get(0), version + " keeps the group name");
            assertArrayEquals(new float[] {1,0,0}, java.util.Arrays.copyOf(model.skeleton().pivots(),3),
                    version + " keeps the group pivot");
            assertEquals(0, model.skeleton().parent(1), version);
            assertArrayEquals(new float[] {0,0,(float) (Math.PI / 2)},
                    java.util.Arrays.copyOf(model.bindPose().rotations(),3), version + " keeps the group rotation");
        }
    }

    @Test void visibilityAndMirrorUvReachThePoseAndTheFaceMetadata() throws Exception {
        String cube = CUBE.replace("\"origin\":[0,0,0]", "\"origin\":[0,0,0],\"box_uv\":true,\"mirror_uv\":true")
                .replace("\"east\":{\"uv\":[0,0,16,16],\"texture\":0}",
                        "\"east\":{\"texture\":0},\"west\":{\"texture\":0},\"up\":{\"texture\":0},"
                                + "\"down\":{\"texture\":0},\"south\":{\"texture\":0},\"north\":{\"texture\":0}");
        String outliner = "[{\"uuid\":\"g\",\"name\":\"hidden\",\"visibility\":false,\"children\":[\"u1\"]}]";
        var model = read(project("4.10", cube, outliner, ""));
        assertTrue(model.bindPose().ownHidden()[0], "visibility:false hides the owning bone");
        assertTrue(model.bindPose().childrenHidden()[0], "visibility:false propagates to children");
        assertFalse(model.bindPose().ownHidden()[1]);
        assertTrue(model.meshes().get(0).faces().stream().allMatch(ModelDocument.Face::mirrored),
                "mirror_uv is recorded on every generated face");
    }

    @Test void diagnosticsStayBoundedAndAreAbsentWhenNothingDegrades() throws Exception {
        var clean = new ArrayList<BbmodelDiagnostic>();
        read(project("4.10", CUBE, "[\"u1\"]",
                ",\"textures\":[{\"uuid\":\"tex\",\"relative_path\":\"texture.png\"}]"), clean);
        assertTrue(clean.isEmpty(), "a fully supported project reports nothing: " + clean);
        // One note per affected element, so a Host can point at the offending bones.
        var many = new ArrayList<BbmodelDiagnostic>();
        assertEquals(40, read(meshProject(40), many).skeleton().boneCount());
        assertEquals(40, many.stream().filter(d -> d.code().equals(BbmodelDiagnostic.ELEMENT_DEGRADED)).count());
        // A hostile project cannot grow the note list without bound.
        var huge = new ArrayList<BbmodelDiagnostic>();
        assertEquals(600, read(meshProject(600), huge).skeleton().boneCount());
        assertEquals(512, huge.size(), "retained diagnostics are capped");
        // An immutable sink is a caller mistake, not a reason to fail an otherwise importable project.
        assertEquals(1, read(project("4.10", CUBE, "[]", ""), List.of()).skeleton().boneCount());
    }

    private static String meshProject(int count) {
        var elements = new StringBuilder();
        var outliner = new StringBuilder("[");
        for (int i = 0; i < count; i++) {
            if (i > 0) { elements.append(','); outliner.append(','); }
            elements.append("{\"name\":\"m").append(i).append("\",\"type\":\"mesh\",\"uuid\":\"m").append(i).append("\"}");
            outliner.append('"').append('m').append(i).append('"');
        }
        outliner.append(']');
        return project("4.10", elements.toString(), outliner.toString(), "");
    }
}
