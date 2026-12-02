package dev.spm.core.format.ysm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.common.InputSnapshot;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * YesSteveModel domains as a format adapter: raw archives, catalogue folders, V3 envelopes and
 * compiled wire payloads.
 *
 * <p>The four shapes share one adapter because they are one family: a caller that names
 * {@link FormatHint#YSM} or {@link FormatHint#YSM_PAYLOAD} is asking for this importer, and automatic
 * selection recognises the same envelope magic the decoders do. Everything below the adapter
 * ({@link RawYsmParser}, the codecs, the historical importer) keeps its behaviour; only the
 * orchestration moved here, so {@code parser} no longer contains one format's internals.
 */
public final class YsmModelAdapter implements ModelFormatAdapter {
    @Override public String formatId() { return "ysm"; }
    @Override public boolean supports(FormatHint hint) {
        return hint == FormatHint.YSM || hint == FormatHint.YSM_PAYLOAD || hint == FormatHint.AUTO;
    }
    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        Objects.requireNonNull(entry);
        Objects.requireNonNull(prefix);
        if (!supports(hint)) return false;
        if (hint != FormatHint.AUTO) return true;
        return envelope(prefixArray(prefix)) || catalogueEntry(entry);
    }
    @Override public boolean acceptsDocument(ImportRequest request, byte[] bytes, DocumentProbe probe) throws IOException {
        if (envelope(bytes)) return true;
        return catalogueEntry(request.source().entry()) && request.source().resolver() instanceof ResourceCatalog;
    }
    @Override public ImportResult importModel(ImportRequest request) throws ModelImportException {
        Objects.requireNonNull(request);
        try (var transaction = new ImportTransaction()) {
            request.cancellation().check();
            if (!supports(request.hint())) throw failure(request, ImportErrorCode.UNSUPPORTED_FORMAT, null);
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
                byte[] bytes = snapshot.bytes();
                ModelSourceKind kind = request.hint() == FormatHint.YSM_PAYLOAD
                        ? importPayload(transaction, request, bytes)
                        : importArchiveOrEnvelope(transaction, request, bytes);
                request.cancellation().check();
                return transaction.finish(summary(transaction, kind));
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

    private ModelSourceKind importArchiveOrEnvelope(ImportTransaction transaction, ImportRequest request, byte[] bytes)
            throws IOException, ModelImportException {
        if (request.source().resolver() instanceof ResourceCatalog catalog
                && catalogueEntry(request.source().entry())) {
            RawYsmParser.parseCatalog(catalog, request, transaction);
            return ModelSourceKind.YSM_MANIFEST;
        }
        if (isV3(bytes)) {
            try (var payload = YsmEnvelopeCodec.decode(bytes, request.policy(), request.budget(), request.cancellation())) {
                historical(transaction, request, YsmModelImporter.importPayload(payload, request.policy(),
                        request.budget(), request.cancellation()));
            }
            return ModelSourceKind.YSM_COMPILED_WIRE;
        }
        var archive = YsmArchiveCodec.decode(bytes, request.policy(), request.budget(), request.cancellation());
        transaction.retain(archive);
        RawYsmParser.parse(archive, request, transaction);
        return archive.entries().contains(new ResourceKey("ysm.json"))
                ? ModelSourceKind.YSM_MANIFEST : ModelSourceKind.YSM_LEGACY_ARCHIVE;
    }
    private ModelSourceKind importPayload(ImportTransaction transaction, ImportRequest request, byte[] bytes)
            throws IOException, ModelImportException {
        var historicalBytes = YsmHistoricalCodec.decodeForImport(bytes, request.policy(), request.budget(), request.cancellation());
        YsmImportResult imported;
        try {
            imported = YsmModelImporter.importPayload(historicalBytes, request.policy(), request.budget(), request.cancellation());
        } catch (IOException | RuntimeException | Error problem) {
            historicalBytes.close();
            throw problem;
        }
        historical(transaction, request, imported);
        return ModelSourceKind.YSM_COMPILED_WIRE;
    }
    private void historical(ImportTransaction transaction, ImportRequest request, YsmImportResult imported)
            throws IOException, ModelImportException {
        transaction.retain(imported);
        transaction.resources(ResourceCatalog.of(imported.resources(), imported::open));
        for (var variant : imported.variants()) {
            if (variant.document().isEmpty()) {
                throw failure(request, ImportErrorCode.UNSUPPORTED_FEATURE, new IOException(variant.limitation()));
            }
            transaction.add(variant.sourceType() + "/" + variant.sourceKey(), variant.document().orElseThrow());
        }
    }

    /**
     * Describes the result from what was actually added.
     *
     * <p>Authored slot names are read from the archived definitions, verbatim: the kernel does not
     * translate a YSM animation or controller name into vocabulary of its own.
     */
    private static ModelSummary summary(ImportTransaction transaction, ModelSourceKind kind) {
        var slots = new LinkedHashSet<String>();
        var documents = transaction.documents();
        for (ModelDocument document : documents) {
            if (document.metadata().get("animations") instanceof JsonObject definitions) {
                slots.addAll(definitions.values().keySet());
            }
            if (document.metadata().get("animation_controllers") instanceof JsonObject definitions) {
                slots.addAll(definitions.values().keySet());
            }
        }
        return new ModelSummary(kind, AnimationCapabilities.unprobed(), documents.size(), slots);
    }

    private static boolean envelope(byte[] bytes) {
        return isV3(bytes) || startsWithYsGp(bytes);
    }
    private static byte[] prefixArray(ByteBuffer prefix) {
        byte[] copy = new byte[prefix.remaining()];
        for (int index = 0; index < copy.length; index++) copy[index] = prefix.get(prefix.position() + index);
        return copy;
    }
    private static boolean isV3(byte[] bytes) {
        return bytes.length >= 7 && (bytes[0] & 255) == 0xEF && (bytes[1] & 255) == 0xBB && (bytes[2] & 255) == 0xBF
                && bytes[3] == 'Y' && bytes[4] == 'S' && bytes[5] == 'G' && bytes[6] == 'P';
    }
    private static boolean startsWithYsGp(byte[] bytes) {
        return bytes.length >= 4 && bytes[0] == 'Y' && bytes[1] == 'S' && bytes[2] == 'G' && bytes[3] == 'P';
    }
    private static boolean catalogueEntry(ResourceKey entry) {
        String path = entry.path();
        return path.equals("ysm.json") || path.equals("main.json") || path.endsWith("/ysm.json") || path.endsWith("/main.json");
    }
    private static ModelImportException failure(ImportRequest request, ImportErrorCode code, Throwable cause) {
        String text = code.name();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) text += ": " + cause.getMessage();
        if (text.length() > 2048) text = text.substring(0, 2048);
        return new ModelImportException(new ImportDiagnostic(ImportDiagnostic.Severity.ERROR, code,
                request.source().entry(), -1, text), cause);
    }
}
