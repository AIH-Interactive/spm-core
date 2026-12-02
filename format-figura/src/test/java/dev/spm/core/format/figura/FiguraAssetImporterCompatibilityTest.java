package dev.spm.core.format.figura;

import dev.spm.core.api.*;
import dev.spm.core.format.bbmodel.BbmodelAnimationLibrary;
import dev.spm.core.format.bbmodel.BbmodelJsonImporter;
import dev.spm.core.scene.ScriptBudget;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The archive shapes real Figura avatars use: Windows separators, blank texture paths beside an
 * embedded base64 payload, jpg/webp art, one unreadable companion file, and one broken model among
 * working siblings. Every one of those must import, and the failure boundary must stay observable.
 */
final class FiguraAssetImporterCompatibilityTest {
    private static final String PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2XkAAAAASUVORK5CYII=";
    private static final byte[] MODEL = """
        {"meta":{"format_version":"4.10","model_format":"free"},"name":"owned-cube",
         "textures":[{"uuid":"skin","relative_path":"texture.png"}],
         "elements":[{"name":"cube","uuid":"cube","type":"cube","from":[0,0,0],"to":[16,16,16],"origin":[0,0,0],
                      "faces":{"east":{"uv":[0,0,16,16],"texture":0}}}],
         "outliner":[{"name":"part","uuid":"group","origin":[8,0,0],"rotation":[0,0,90],"children":["cube"]}]}
        """.getBytes(StandardCharsets.UTF_8);

    private static byte[] zip(Map<String, byte[]> files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    private static Map<String, byte[]> files() {
        var files = new LinkedHashMap<String, byte[]>();
        files.put("avatar.json", new byte[0]);
        files.put("model.bbmodel", MODEL);
        files.put("texture.png", new byte[] {1, 2, 3});
        return files;
    }
    private static ImportRequest request(byte[] source, ResourceBudget budget, CancellationToken token) {
        return new ImportRequest(new ModelSource("compat-fixture", new ResourceKey("compat.figura.zip"),
                key -> new ByteArrayInputStream(source)), FormatHint.FIGURA, DecodePolicy.conservative(), budget, token);
    }
    private static ImportResult importZip(Map<String, byte[]> files, ResourceBudget budget) throws Exception {
        return new FiguraAssetImporter().importModel(request(zip(files), budget, new CancellationToken()));
    }
    private static String messages(ImportResult result, ImportErrorCode code) {
        return result.diagnostics().stream().filter(d -> d.code() == code)
                .map(ImportDiagnostic::message).reduce("", (a, b) -> a + " | " + b);
    }

    @Test void aBlankTexturePathUsesTheEmbeddedBase64Payload() throws Exception {
        String embedded = """
            {"meta":{"format_version":"4.10","model_format":"free"},"name":"embedded",
             "textures":[{"uuid":"emb","relative_path":"","source":"data:image/png;base64,%s"}],
             "elements":[{"name":"cube","uuid":"cube","type":"cube","from":[0,0,0],"to":[8,8,8],"origin":[0,0,0],
                          "faces":{"east":{"uv":[0,0,8,8],"texture":0}}}],
             "outliner":[{"name":"part","uuid":"group","children":["cube"]}]}
            """.formatted(PNG_B64);
        var files = new LinkedHashMap<String, byte[]>();
        files.put("avatar.json", new byte[0]);
        files.put("model.bbmodel", embedded.getBytes(StandardCharsets.UTF_8));
        var budget = new ResourceBudget(1 << 20);
        try (var result = importZip(files, budget)) {
            var document = result.models().get(0).asset().document();
            var material = document.materials().get(1);
            assertEquals(1, material.resources().size(), "a blank relative_path is the absence of a path, not a path");
            var key = material.resources().get(0);
            try (var stream = result.resources().open(key)) {
                assertTrue(stream.readAllBytes().length > 0, "the embedded texture is part of the resource domain");
            }
        }
        assertEquals(0, budget.used());
    }

    @Test void windowsSeparatorsAreNormalizedInsteadOfFailingTheArchive() throws Exception {
        var files = new LinkedHashMap<String, byte[]>();
        files.put("avatar.json", new byte[0]);
        files.put("scripts\\main.lua", "function events.render() end".getBytes(StandardCharsets.UTF_8));
        files.put("models\\model.bbmodel", MODEL);
        files.put("texture.png", new byte[] {1, 2, 3});
        var budget = new ResourceBudget(1 << 20);
        try (var result = importZip(files, budget)) {
            assertEquals(List.of("models/model.bbmodel"), result.models().stream().map(ImportResult.Model::key).toList());
            assertTrue(result.resources() instanceof ResourceCatalog);
            try (var script = result.resources().open(new ResourceKey("scripts/main.lua"))) {
                assertTrue(new String(script.readAllBytes(), StandardCharsets.UTF_8).contains("events.render"),
                        "a script key keeps the same normalization the runtime uses");
            }
        }
        assertEquals(0, budget.used());
    }

    @Test void jpgAndWebpArtIsAcceptedAndUnrecognisedEntriesAreSkippedWithANote() throws Exception {
        String model = new String(MODEL, StandardCharsets.UTF_8).replace("texture.png", "skin.jpg");
        var files = new LinkedHashMap<String, byte[]>();
        files.put("avatar.json", new byte[0]);
        files.put("model.bbmodel", model.getBytes(StandardCharsets.UTF_8));
        files.put("skin.jpg", new byte[] {1});
        files.put("art/source.psd", new byte[] {2});
        files.put("texture.webp", new byte[] {3});
        var budget = new ResourceBudget(1 << 20);
        try (var result = importZip(files, budget)) {
            assertEquals(1, result.models().size());
            var material = result.models().get(0).asset().document().materials().get(1);
            assertEquals(List.of(new ResourceKey("skin.jpg")), material.resources());
            String notes = messages(result, ImportErrorCode.UNSUPPORTED_FEATURE);
            assertTrue(notes.contains("art/source.psd"), "an unknown companion is skipped and recorded: " + notes);
        }
        assertEquals(0, budget.used());
    }

    @Test void oneBrokenModelIsSkippedWhileItsSiblingsStillImport() throws Exception {
        var files = files();
        files.put("broken.bbmodel", "{\"meta\":{\"format_version\":\"4.10\"}}".getBytes(StandardCharsets.UTF_8));
        var budget = new ResourceBudget(1 << 20);
        try (var result = importZip(files, budget)) {
            assertEquals(List.of("model.bbmodel"), result.models().stream().map(ImportResult.Model::key).toList(),
                    "the importable model survives its broken sibling");
            String notes = messages(result, ImportErrorCode.MALFORMED_INPUT);
            assertTrue(notes.contains("model-skipped: broken.bbmodel"), "the skip is distinguishable from a package failure: " + notes);
        }
        assertEquals(0, budget.used(), "a skipped model releases every credit it held");
    }

    @Test void aBatchWhereEveryModelFailsStillFailsAsAWhole() throws Exception {
        var files = new LinkedHashMap<String, byte[]>();
        files.put("avatar.json", new byte[0]);
        files.put("broken.bbmodel", "{\"meta\":{\"format_version\":\"4.10\"}}".getBytes(StandardCharsets.UTF_8));
        var budget = new ResourceBudget(1 << 20);
        var failure = assertThrows(ModelImportException.class, () -> importZip(files, budget));
        assertEquals(ImportErrorCode.MALFORMED_INPUT, failure.diagnostic().code());
        assertTrue(failure.diagnostic().message().contains("no supported model or script"),
                "an all-skipped batch never publishes an empty success: " + failure.diagnostic().message());
        assertEquals(0, budget.used());
    }

    @Test void bijmodelVersionDowngradesSurfaceInTheArchiveDiagnostics() throws Exception {
        String legacy = new String(MODEL, StandardCharsets.UTF_8).replace("\"4.10\"", "\"4.0\"");
        var files = files();
        files.put("model.bbmodel", legacy.getBytes(StandardCharsets.UTF_8));
        try (var result = importZip(files, new ResourceBudget(1 << 20))) {
            String notes = messages(result, ImportErrorCode.UNSUPPORTED_FEATURE);
            assertTrue(notes.contains("version-downgrade"), "a 4.0 project tells the Host it used the legacy path: " + notes);
        }
    }

    @Test void theAnimationLibrarySamplingMatchesTheFiguraRuntimeItReplaces() throws Exception {
        // The flattened keyframes form: what the earlier converter emitted, and what the Figura
        // runtime still evaluates. Both paths must agree, or moving a Host over changes playback.
        String animated = """
            {"meta":{"format_version":"4.10","model_format":"free"},"name":"avatar",
             "elements":[{"name":"cube","uuid":"cube","type":"cube","from":[0,0,0],"to":[8,8,8],"origin":[0,0,0],
                          "faces":{"east":{"uv":[0,0,8,8],"texture":null}}}],
             "outliner":[{"name":"part","uuid":"group","origin":[0,0,0],"rotation":[0,0,0],"children":["cube"]}],
             "animations":[{"name":"wave","loop":"loop","length":1.0,
               "animators":{"group":{"name":"part","type":"bone","keyframes":[
                 {"channel":"rotation","time":0.0,"data_points":[{"x":0,"y":0,"z":0}]},
                 {"channel":"rotation","time":1.0,"data_points":[{"x":0,"y":0,"z":90}]},
                 {"channel":"position","time":0.0,"data_points":[{"x":0,"y":0,"z":0}]},
                 {"channel":"position","time":1.0,"data_points":[{"x":16,"y":0,"z":0}]},
                 {"channel":"scale","time":0.0,"data_points":[{"x":1,"y":1,"z":1}]},
                 {"channel":"scale","time":1.0,"data_points":[{"x":2,"y":2,"z":2}]}]}}}]}
            """;
        var document = BbmodelJsonImporter.importJson(animated.getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(1 << 20), new CancellationToken());
        var clips = FiguraAnimationSupport.compile(document);
        var clip = clips.get("wave");
        assertNotNull(clip);
        clip.play();
        clip.time = 0.5;
        float[] expectedRotations = new float[document.skeleton().boneCount() * 3];
        float[] expectedTranslations = new float[document.skeleton().boneCount() * 3];
        float[] expectedScales = new float[document.skeleton().boneCount() * 3];
        Arrays.fill(expectedScales, 1f);
        FiguraAnimationSupport.evaluateAll(List.of(clip), expectedRotations, expectedTranslations, expectedScales,
                new ScriptBudget(100_000L, 32, new CancellationToken()));

        var library = BbmodelAnimationLibrary.compile(document);
        float[] rotations = new float[document.skeleton().boneCount() * 3];
        float[] translations = new float[document.skeleton().boneCount() * 3];
        float[] scales = new float[document.skeleton().boneCount() * 3];
        Arrays.fill(scales, 1f);
        library.sample("wave", 0.5, rotations, translations, scales);
        assertArrayEquals(expectedRotations, rotations, 1e-6f);
        assertArrayEquals(expectedTranslations, translations, 1e-6f);
        assertArrayEquals(expectedScales, scales, 1e-6f);
    }
}
