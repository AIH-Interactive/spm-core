package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.api.ModelDocument.JsonObject;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Registration symmetry: a format is an adapter, not an enum constant.
 *
 * <p>The parser used to carry a built-in switch and add one adapter after its own duplicate-id check,
 * so a new format had to be published in {@link FormatHint} first. These tests pin the replacement
 * contract: a caller-supplied adapter is consulted for automatic selection before any built-in, an
 * explicit hint goes to whichever adapter claims it, and every published hint is served by some
 * registered adapter.
 */
final class AdapterRoutingTest {
    private static ImportRequest request(FormatHint hint, byte[] bytes, ResourceBudget budget) {
        return new ImportRequest(new ModelSource("fixture", new ResourceKey("fixture.bin"),
                key -> new ByteArrayInputStream(bytes)), hint, DecodePolicy.conservative(), budget,
                new CancellationToken());
    }
    /** Adapter that claims whatever hint it is told to and answers with one synthetic document. */
    private static ModelFormatAdapter fake(String id, FormatHint claimed, String identity) {
        return new ModelFormatAdapter() {
            @Override public String formatId() { return id; }
            @Override public boolean supports(FormatHint hint) {
                return hint == claimed || hint == FormatHint.AUTO && claimed == FormatHint.AUTO;
            }
            @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
                return supports(hint);
            }
            @Override public ImportResult importModel(ImportRequest request) {
                var skeleton = new Skeleton(List.of("root"), new int[] {-1}, new float[3]);
                var document = new ModelDocument(identity, "fake", skeleton, List.of(), BonePose.identity(1),
                        List.of(new Material("fake:material", 16, 16, List.of())), List.of(),
                        new JsonObject(Map.of()));
                var asset = new ModelAsset(document, List.of());
                return new ImportResult(List.of(new ImportResult.Model("main", asset)), List.of(),
                        key -> new ByteArrayInputStream(new byte[0]), () -> { },
                        new ModelSummary(ModelSourceKind.UNKNOWN, AnimationCapabilities.none(), 1,
                                Set.of("authored-slot")));
            }
        };
    }

    @Test void anAutoAdapterIsSelectedBeforeAnyBuiltIn() throws Exception {
        var budget = new ResourceBudget(1 << 20);
        var parser = new SpmModelParser(List.of(fake("fake", FormatHint.AUTO, "fake-auto")));
        // A JSON document the built-in bbmodel adapter would also consider.
        byte[] bytes = "{\"elements\":[],\"outliner\":[]}".getBytes(StandardCharsets.UTF_8);
        try (var result = parser.importModel(request(FormatHint.AUTO, bytes, budget))) {
            assertEquals("fake-auto", result.models().get(0).asset().document().identity(),
                    "a registered adapter wins automatic selection");
            var summary = assertPresent(result.summary());
            assertEquals(ModelSourceKind.UNKNOWN, summary.kind());
            assertEquals(Set.of("authored-slot"), summary.authorSlots(), "authored names pass through verbatim");
        }
        assertEquals(0, budget.used());
    }

    @Test void anExplicitHintGoesToWhicheverAdapterClaimsIt() throws Exception {
        var budget = new ResourceBudget(1 << 20);
        var parser = new SpmModelParser(List.of(fake("fake-gltf", FormatHint.GLTF, "fake-gltf")));
        try (var result = parser.importModel(request(FormatHint.GLTF, new byte[] {1, 2, 3}, budget))) {
            assertEquals("fake-gltf", result.models().get(0).asset().document().identity(),
                    "a caller-supplied adapter shadows the built-in for the hint it claims");
        }
        assertEquals(0, budget.used());
    }

    @Test void everyPublishedHintIsServedByARegisteredAdapter() {
        var parser = new SpmModelParser();
        for (FormatHint hint : FormatHint.values()) {
            assertTrue(parser.supports(hint), hint + " must be served by some registered adapter");
        }
        assertTrue(parser.adapters().size() >= 6, "the built-in formats are adapters too");
        var ids = new LinkedHashSet<String>();
        for (var adapter : parser.adapters()) assertTrue(ids.add(adapter.formatId()), "duplicate id " + adapter.formatId());
    }

    @Test void anUnroutableDocumentFailsWithoutPublishingOwners() {
        var budget = new ResourceBudget(1 << 20);
        var parser = new SpmModelParser();
        var failure = assertThrows(ModelImportException.class,
                () -> parser.importModel(request(FormatHint.AUTO, new byte[] {1, 2, 3}, budget)));
        assertEquals(ImportErrorCode.UNSUPPORTED_FORMAT, failure.diagnostic().code());
        assertEquals(0, budget.used());
    }

    @Test void mxcMagicRoutesMalformedContainersWithoutLeakingCredits() {
        var parser = new SpmModelParser();
        var budget = new ResourceBudget(1<<20);
        byte[] signature = dev.spm.core.format.mxc.AssetContainerConstant.magic();
        for (var hint : List.of(FormatHint.AUTO, FormatHint.YSM_V3)) {
            var failure = assertThrows(ModelImportException.class, () -> parser.importModel(request(hint,signature,budget)));
            assertEquals(ImportErrorCode.MALFORMED_INPUT, failure.diagnostic().code());
            assertEquals(0,budget.used());
        }
        var mismatch = assertThrows(ModelImportException.class,
                () -> parser.importModel(request(FormatHint.YSM_V3,new byte[]{1,2,3},budget)));
        assertEquals(ImportErrorCode.UNSUPPORTED_FORMAT,mismatch.diagnostic().code());
        assertEquals(0,budget.used());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="spm.mxc.corpus",matches=".+")
    void mxcCorpusRoutesWithMagicAndExplicitHint() throws Exception {
        var parser = new SpmModelParser();
        try (var stream = java.nio.file.Files.list(java.nio.file.Path.of(System.getProperty("spm.mxc.corpus")))) {
            var files = stream.filter(f -> f.toString().endsWith(".mxc")).toList();
            assertEquals(5,files.size());
            for (var file : files) {
                var source = new ModelSource("sample",new ResourceKey("model.bin"),key -> java.nio.file.Files.newInputStream(file));
                for (var hint : List.of(FormatHint.AUTO,FormatHint.YSM_V3)) {
                    var budget = new ResourceBudget(1L<<30);
                    try (var result = parser.importModel(new ImportRequest(source,hint,DecodePolicy.localModel(),budget,new CancellationToken()))) {
                        var model = result.models().stream().filter(m -> m.key().equals("main")).findFirst().orElseThrow();
                        var doc = model.asset().document();
                        assertEquals("ysm-v3",doc.sourceFormat());
                        assertFalse(doc.meshes().isEmpty());
                        assertTrue(doc.meshes().get(0).vertices().vertexCount()>0);
                        assertTrue(doc.metadata().values().containsKey("animations"));
                        assertFalse(result.diagnostics().isEmpty());
                        var skin = doc.materials().get(1);
                        try (var imageStream = result.resources().open(skin.resources().get(0))) {
                            assertEquals(16, imageStream.readNBytes(16).length);
                        }
                    }
                    assertEquals(0,budget.used());
                }
            }
        }
    }

    private static <T> T assertPresent(Optional<T> value) {
        assertTrue(value.isPresent(), "expected a value");
        return value.orElseThrow();
    }}
