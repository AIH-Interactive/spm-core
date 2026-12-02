package dev.spm.core.parser;

import dev.spm.core.api.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The optional summary a Host reads before deciding how to present an import.
 *
 * <p>It is additive: an adapter that predates it still returns a usable result, and a caller that
 * does not know the type simply ignores it.
 */
final class ModelSummaryTest {
    private static final byte[] BBMODEL = """
        {"meta":{"format_version":"4.10","model_format":"free"},"name":"hero",
         "resolution":{"width":64,"height":32},
         "elements":[{"name":"cube","uuid":"u1","type":"cube","from":[0,0,0],"to":[8,8,8],"origin":[0,0,0],
                      "faces":{"east":{"uv":[0,0,8,8],"texture":null}}}],
         "outliner":[{"uuid":"g","name":"body","origin":[0,0,0],"children":["u1"]}],
         "animations":[{"name":"wave","animation_length":1.0,
           "animators":{"a":{"name":"body","type":"bone","rotation":{"0":[0,0,0],"1":[0,0,90]}}}}]}
        """.getBytes(StandardCharsets.UTF_8);

    private static ImportRequest request(byte[] bytes) {
        return new ImportRequest(new ModelSource("fixture", new ResourceKey("hero.bbmodel"),
                key -> new ByteArrayInputStream(bytes)), FormatHint.AUTO, DecodePolicy.conservative(),
                new ResourceBudget(64L << 20), new CancellationToken());
    }

    @Test void aBlockbenchImportReportsKindCapabilitiesAndAuthoredSlots() throws Exception {
        var budget = request(BBMODEL).budget();
        try (var result = new SpmModelParser().importModel(request(BBMODEL))) {
            var summary = result.summary().orElseThrow();
            assertEquals(ModelSourceKind.BBMODEL_PROJECT, summary.kind());
            assertEquals(1, summary.variantCount());
            assertEquals(java.util.Set.of("wave"), summary.authorSlots(),
                    "slot names are the author's spelling, not kernel vocabulary");
            assertEquals(AnimationCapabilities.Coverage.MEASURED, summary.animation().coverage());
            assertTrue(summary.animation().effective().contains("rotation"));
            assertTrue(summary.animation().ineffective().contains("timeline"));
        }
        assertEquals(0, budget.used());
    }

    @Test void aResultWithoutASummaryReportsEmptyRatherThanFailing() {
        var result = new ImportResult(java.util.List.of(), java.util.List.of(),
                key -> new ByteArrayInputStream(new byte[0]), () -> { });
        assertTrue(result.summary().isEmpty(), "an adapter that predates the summary is still usable");
        result.close();
    }
}

