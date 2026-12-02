package dev.spm.core.format.bbmodel;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.common.InputSnapshot;
import dev.spm.core.format.common.JsonKeys;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Blockbench projects as a format adapter.
 *
 * <p>The importer itself is static ({@link BbmodelJsonImporter}); this class adds the two things the
 * orchestrator needs from a format: a content probe owned by the format rather than by
 * {@link FormatHint}, and a {@link ModelSummary} whose animation capabilities are measured from the
 * payload that was actually imported.
 */
public final class BbmodelModelAdapter implements ModelFormatAdapter {
    @Override public String formatId() { return "bbmodel"; }
    @Override public boolean supports(FormatHint hint) {
        return hint == FormatHint.BBMODEL || hint == FormatHint.AUTO;
    }
    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        Objects.requireNonNull(entry);
        Objects.requireNonNull(prefix);
        return supports(hint) && JsonKeys.startsWithObject(prefix);
    }
    @Override public boolean acceptsDocument(ImportRequest request, byte[] bytes, DocumentProbe probe) throws IOException {
        // A Blockbench project is identified by its element list plus an outliner; either alone also
        // appears in unrelated JSON, so both are required.
        return probe.hasKey("elements") && probe.hasKey("outliner");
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
                var diagnostics = new ArrayList<BbmodelDiagnostic>();
                var asset = BbmodelJsonImporter.importAsset(snapshot.bytes(), request.policy(), request.budget(),
                        request.cancellation(), BbmodelJsonImporter.RotationOrder.ZYX, diagnostics);
                for (BbmodelDiagnostic diagnostic : diagnostics) {
                    transaction.diagnostic(new ImportDiagnostic(diagnostic.severity(), codeFor(diagnostic.code()),
                            request.source().entry(), -1, diagnostic.code() + " - " + diagnostic.message()));
                }
                var document = asset.document();
                transaction.add("main", asset);
                transaction.resources(request.source().resolver());
                request.cancellation().check();
                return transaction.finish(new ModelSummary(ModelSourceKind.BBMODEL_PROJECT,
                        BbmodelAnimationLibrary.capabilities(document), 1, BbmodelAnimationLibrary.authorSlots(document)));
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
    }

    private static ImportErrorCode codeFor(String code) {
        return switch (code) {
            case BbmodelDiagnostic.VERSION_DOWNGRADE, BbmodelDiagnostic.ELEMENT_DEGRADED,
                 BbmodelDiagnostic.CUBE_RESCALE_IGNORED, BbmodelDiagnostic.UV_ROTATION_IGNORED,
                 BbmodelDiagnostic.TEXTURE_REFERENCE_DEGRADED -> ImportErrorCode.UNSUPPORTED_FEATURE;
            default -> ImportErrorCode.MALFORMED_INPUT;
        };
    }
    private static ModelImportException failure(ImportRequest request, ImportErrorCode code, Throwable cause) {
        String text = code.name();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) text += ": " + cause.getMessage();
        if (text.length() > 2048) text = text.substring(0, 2048);
        return new ModelImportException(new ImportDiagnostic(ImportDiagnostic.Severity.ERROR, code,
                request.source().entry(), -1, text), cause);
    }
}

