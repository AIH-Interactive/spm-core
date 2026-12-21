package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.format.common.*;
import java.io.IOException;
import java.util.concurrent.CancellationException;

/** Shared ownership and failure handling for the static format readers. */
abstract class StaticCpmAdapter implements ModelFormatAdapter {
    abstract ModelDocument decode(ImportRequest request, CpmPackage pack, BoundedJson.Quota quota,
                                  ImportTransaction tx) throws IOException;
    abstract String previewWarning();

    @Override public ImportResult importModel(ImportRequest request) throws ModelImportException {
        var entry = request.source().entry();
        try (var tx = new ImportTransaction();
             var quota = new BoundedJson.Quota(request.policy(),request.budget(),request.cancellation())) {
            request.cancellation().check();
            var pack = new CpmPackage(request,quota);
            tx.resources(request.source().resolver());
            var document = decode(request,pack,quota,tx);

            tx.diagnostic(new ImportDiagnostic(ImportDiagnostic.Severity.WARNING,
                    ImportErrorCode.UNSUPPORTED_FEATURE,entry,-1,
                    previewWarning()));
            request.cancellation().check();
            for (var ticket : quota.transfer()) tx.retain(ticket);
            tx.add("main",document);
            // Old hosts exhaustively switch on ModelSourceKind. The specific ID lives in sourceFormat.
            return tx.finish(new ModelSummary(ModelSourceKind.UNKNOWN,AnimationCapabilities.unprobed(),1,java.util.Set.of()));
        } catch (ModelImportException e) {
            throw e;
        } catch (DecodeLimitException e) {
            throw CpmPackage.failure(entry,e.code(),e.getMessage(),e);
        } catch (CancellationException e) {
            throw CpmPackage.failure(entry,ImportErrorCode.CANCELLED,"Cancelled",e);
        } catch (ResourceBudgetExceededException e) {
            throw CpmPackage.failure(entry,ImportErrorCode.BUDGET_EXCEEDED,"Budget exceeded",e);
        } catch (IOException | IllegalArgumentException | ArithmeticException e) {
            throw CpmPackage.failure(entry,ImportErrorCode.MALFORMED_INPUT,e.getMessage(),e);
        }
    }
}
