package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.format.common.BoundedJson;
import dev.spm.core.format.common.InputSnapshot;
import java.io.IOException;

/** One encoded byte limit, entry count and construction quota across all parts. */
final class CpmPackage {
    private final ImportRequest request;
    private final BoundedJson.Quota quota;
    private final String directory;
    private long remaining;
    private int entries;

    CpmPackage(ImportRequest request, BoundedJson.Quota quota) {
        this.request = request;
        this.quota = quota;
        remaining = request.policy().maxInputBytes();
        String path = request.source().entry().path();
        directory = path.substring(0,path.lastIndexOf('/')+1);
    }

    ResourceKey sibling(String name) throws IOException {
        quota.charge(96L+4L*(directory.length()+name.length()));
        var relative = new ResourceKey(name);
        return new ResourceKey(directory + relative.path());
    }

    JsonObject read(ResourceKey key) throws ModelImportException {
        var policy = request.policy();
        if (entries++ >= policy.maxEntries())
            throw failure(key,ImportErrorCode.RESOURCE_LIMIT,"Too many package entries",null);
        var limit = new DecodePolicy(remaining,policy.maxExpandedBytes(),policy.maxEntries(),
                policy.maxStringBytes(),policy.maxDepth(),policy.maxObjects(),policy.maxCollectionEntries());
        var bounded = new ImportRequest(request.source(),request.hint(),limit,request.budget(),
                request.cancellation(),request.sourceProfile(),request.actionProfile());
        try (var snapshot = InputSnapshot.read(bounded,key,request.source().resolver())) {
            remaining -= snapshot.bytes().length;
            try {
                return BoundedJson.read(snapshot.bytes(),quota);
            } catch (DecodeLimitException e) {
                throw failure(key,e.code(),e.getMessage(),e);
            } catch (IOException e) {
                throw failure(key,ImportErrorCode.MALFORMED_INPUT,e.getMessage(),e);
            }
        } catch (ModelImportException e) {
            throw e;
        } catch (InputSnapshot.InputLimitException e) {
            throw failure(key,ImportErrorCode.INPUT_LIMIT,e.getMessage(),e);
        } catch (IOException e) {
            throw failure(key,ImportErrorCode.SOURCE_IO,e.getMessage(),e);
        }
    }

    static ModelImportException failure(ResourceKey key, ImportErrorCode code, String text, Throwable cause) {
        for (Throwable e = cause; e != null; e = e.getCause())
            if (e instanceof ResourceBudgetExceededException) code = ImportErrorCode.BUDGET_EXCEEDED;
        if (text == null || text.isBlank()) text = code.name();
        return new ModelImportException(new ImportDiagnostic(ImportDiagnostic.Severity.ERROR,
                code,key,-1,text.substring(0,Math.min(2048,text.length()))),cause);
    }
}
