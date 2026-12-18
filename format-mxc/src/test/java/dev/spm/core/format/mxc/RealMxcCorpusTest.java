package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.FormatHint;
import dev.spm.core.api.ImportDiagnostic;
import dev.spm.core.api.ImportRequest;
import dev.spm.core.api.ModelSource;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.api.ResourceKey;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

/** Local-only validation against the user-exported official v3.0-snap2 corpus. */
@EnabledIfSystemProperty(named = "spm.mxc.corpus", matches = ".+")
class RealMxcCorpusTest {
    @Test void verifiesEveryRealContainerAndChunkHash() throws Exception {
        List<Path> files;
        try (var stream = Files.list(Path.of(System.getProperty("spm.mxc.corpus")))) {
            files = stream.filter(path -> path.getFileName().toString().endsWith(".mxc")).sorted().toList();
        }
        assertEquals(5, files.size(), "expected five real exports");
        var policy = DecodePolicy.localModel();
        var token = new CancellationToken();
        for (Path file : files) {
            byte[] bytes = Files.readAllBytes(file);
            var budget = new ResourceBudget(1L << 30);
            try (AssetContainer container = AssetContainerReader.read(bytes, policy, budget, token)) {
                assertEquals("0.1.2-unstable", container.rawVersion());
                assertEquals("mixel/character", container.schema());
                assertEquals("manifest", container.firstOrdinaryChunkType());
                assertEquals("manifest", container.chunksInOrder().get(1).type());
                assertTrue(container.hasChunk("manifest"));
                for (ChunkInfo chunk : container.chunksInOrder()) {
                    if ("verification".equals(chunk.type())) continue;
                    try (VerifiedPayload payload = container.readLogical(chunk.type(), policy, budget, token)) {
                        assertNotNull(payload);
                    } catch (java.io.IOException failure) {
                        byte[] stored = container.storedBytes(chunk.type());
                        throw new AssertionError(file.getFileName() + " " + chunk.type() + " enc=" + chunk.encoding()
                                + " size=" + chunk.size() + " decode=" + chunk.decodeSize() + " head="
                                + java.util.HexFormat.of().formatHex(java.util.Arrays.copyOf(stored, Math.min(32, stored.length))), failure);
                    }
                }
                assertEquals(bytes.length, budget.used(), "retained source bytes stay charged: " + file);
            }
            assertEquals(0, budget.used(), "all budget credits released: " + file);
        }
    }

    @Test void zeroProgramTranslationFailuresWhenDecoderIsOnClasspath() throws Exception {
        try {
            Class.forName("dev.semaweave.program.PortableProgramCodecs");
        } catch (ClassNotFoundException absent) {
            return;
        }
        List<Path> files;
        try (var stream = Files.list(Path.of(System.getProperty("spm.mxc.corpus")))) {
            files = stream.filter(path -> path.getFileName().toString().endsWith(".mxc")).sorted().toList();
        }
        var adapter = new MxcModelAdapter();
        for (Path file : files) {
            byte[] bytes = Files.readAllBytes(file);
            try (var result = adapter.importModel(new ImportRequest(
                    new ModelSource(file.getFileName().toString(), new ResourceKey(file.getFileName().toString()),
                            k -> new java.io.ByteArrayInputStream(bytes)),
                    FormatHint.YSM_V3, DecodePolicy.localModel(), new ResourceBudget(1L << 30), new CancellationToken()))) {
                for (ImportDiagnostic diag : result.diagnostics()) {
                    assertFalse(diag.message().contains("MXC programs lowered to zero"),
                            () -> file.getFileName() + ": " + diag.message());
                }
            }
        }
    }
}
