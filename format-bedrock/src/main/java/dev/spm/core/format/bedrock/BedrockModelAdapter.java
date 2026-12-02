package dev.spm.core.format.bedrock;

import dev.spm.core.api.*;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.common.InputSnapshot;
import dev.spm.core.format.common.JsonKeys;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Bedrock geometry documents ({@code minecraft:geometry} 1.12.0/1.16.0) as a format adapter.
 *
 * <p>Kept in this module rather than in the orchestrator so the parser holds no format knowledge:
 * automatic selection asks this adapter whether the document carries a {@code minecraft:geometry}
 * key, and adding another JSON format never changes {@link FormatHint}.
 */
public final class BedrockModelAdapter implements ModelFormatAdapter {
    @Override public String formatId() { return "bedrock"; }
    @Override public boolean supports(FormatHint hint) {
        return hint == FormatHint.BEDROCK || hint == FormatHint.AUTO;
    }
    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        Objects.requireNonNull(entry);
        Objects.requireNonNull(prefix);
        return supports(hint) && JsonKeys.startsWithObject(prefix);
    }
    @Override public boolean acceptsDocument(ImportRequest request, byte[] bytes, DocumentProbe probe) throws IOException {
        return probe.hasKey("minecraft:geometry");
    }
    @Override public ImportResult importModel(ImportRequest request) throws ModelImportException {
        Objects.requireNonNull(request);
        try (var transaction = new ImportTransaction()) {
            request.cancellation().check();
            InputSnapshot.Snapshot snapshot;
            try {
                snapshot = InputSnapshot.read(request, request.source().entry(), request.source().resolver());
            } catch (InputSnapshot.InputLimitException limit) {
                throw failure(request, ImportErrorCode.INPUT_LIMIT, limit);
            } catch (IOException source) {
                throw failure(request, ImportErrorCode.SOURCE_IO, source);
            }
            try (snapshot) {
                transaction.retain(snapshot.retain());
                var asset = BedrockJsonImporter.importAsset(snapshot.bytes(), request.policy(),
                        request.budget(), request.cancellation());
                transaction.add("main", asset);
                transaction.resources(request.source().resolver());
                request.cancellation().check();
                return transaction.finish(new ModelSummary(ModelSourceKind.BEDROCK_PACK,
                        AnimationCapabilities.unprobed(), 1, java.util.Set.of()));
            }
        } catch (ModelImportException failure) {
            throw failure;
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw failure(request, ImportErrorCode.CANCELLED, cancelled);
        } catch (ResourceBudgetExceededException exhausted) {
            throw failure(request, ImportErrorCode.BUDGET_EXCEEDED, exhausted);
        } catch (DecodeLimitException limited) {
            throw failure(request, limited.code(), limited);
        } catch (IOException invalid) {
            for (Throwable cause = invalid; cause != null; cause = cause.getCause()) {
                if (cause instanceof ResourceBudgetExceededException) {
                    throw failure(request, ImportErrorCode.BUDGET_EXCEEDED, invalid);
                }
            }
            throw failure(request, ImportErrorCode.MALFORMED_INPUT, invalid);
        } catch (IllegalArgumentException invalid) {
            throw failure(request, ImportErrorCode.MALFORMED_INPUT, invalid);
        } catch (RuntimeException internal) {
            throw failure(request, ImportErrorCode.INTERNAL, internal);
        }
    }    static ModelImportException failure(ImportRequest request, ImportErrorCode code, Throwable cause) {
        String text = code.name();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) text += ": " + cause.getMessage();
        if (text.length() > 2048) text = text.substring(0, 2048);
        return new ModelImportException(new ImportDiagnostic(ImportDiagnostic.Severity.ERROR, code,
                request.source().entry(), -1, text), cause);
    }
}


