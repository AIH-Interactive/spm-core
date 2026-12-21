package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.format.cpm.CpmRemakeAdapter;
import dev.spm.core.format.cpm.CpmLegacyAdapter;
import dev.spm.core.format.cpm.CpmBinaryAdapter;
import dev.spm.core.format.cpm.CpmArchiveAdapter;
import dev.spm.core.format.cpm.CpmProjectAdapter;
import dev.spm.core.format.mxc.MxcModelAdapter;
import dev.spm.core.format.bbmodel.BbmodelModelAdapter;
import dev.spm.core.format.bedrock.BedrockModelAdapter;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.common.InputSnapshot;
import dev.spm.core.format.common.JsonKeys;
import dev.spm.core.format.figura.FiguraAssetImporter;
import dev.spm.core.format.gltf.GltfModelImporter;
import dev.spm.core.format.v3d.V3dModelAdapter;
import dev.spm.core.format.ysm.YsmModelAdapter;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/**
 * Unified independent parser: one snapshot, one selection, one transaction.
 *
 * <p>This class does not know any format. Every domain — YSM archives and compiled payloads, Bedrock
 * geometry, Blockbench projects, glTF, Figura avatars and V3D packages — is a {@link ModelFormatAdapter}
 * registered below, so adding a format is a new adapter rather than an edit to {@link FormatHint} and
 * a new branch here. Selection asks each adapter in turn, caller-supplied adapters first so a Host can
 * shadow a built-in, and {@link FormatHint#AUTO} is answered by the adapters' own content probes.
 */
public final class SpmModelParser implements ModelImporter {
    private final List<ModelFormatAdapter> adapters;
    public SpmModelParser(){this(List.of());}
    public SpmModelParser(List<ModelFormatAdapter> extensions){
        var registered=new ArrayList<>(List.copyOf(extensions));
        addIfAbsent(registered, BedrockModelAdapter.class, BedrockModelAdapter::new);
        addIfAbsent(registered, BbmodelModelAdapter.class, BbmodelModelAdapter::new);
        addIfAbsent(registered, MxcModelAdapter.class, MxcModelAdapter::new);
        addIfAbsent(registered, YsmModelAdapter.class, YsmModelAdapter::new);
        addIfAbsent(registered, V3dModelAdapter.class, V3dModelAdapter::new);
        addIfAbsent(registered, GltfModelImporter.class, GltfModelImporter::new);
        addIfAbsent(registered, FiguraAssetImporter.class, FiguraAssetImporter::new);
        addIfAbsent(registered, CpmRemakeAdapter.class, CpmRemakeAdapter::new);
        addIfAbsent(registered, CpmLegacyAdapter.class, CpmLegacyAdapter::new);
        addIfAbsent(registered, CpmProjectAdapter.class, CpmProjectAdapter::new);
        addIfAbsent(registered, CpmArchiveAdapter.class, CpmArchiveAdapter::new);
        addIfAbsent(registered, CpmBinaryAdapter.class, CpmBinaryAdapter::new);
        var ids=new HashSet<String>();
        for(var adapter:registered){
            if(!adapter.formatId().matches("[a-z][a-z0-9-]{0,63}")||!ids.add(adapter.formatId()))
                throw new IllegalArgumentException("Duplicate or invalid format adapter id");
        }
        this.adapters=List.copyOf(registered);
    }
    /** Registered adapters in selection order; a Host can inspect which formats this instance serves. */
    public List<ModelFormatAdapter> adapters(){return adapters;}
    @Override public boolean supports(FormatHint hint){
        Objects.requireNonNull(hint);
        if(hint==FormatHint.AUTO)return true;
        for(var adapter:adapters)if(adapter.supports(hint))return true;
        return false;
    }
    @Override public ImportResult importModel(ImportRequest request) throws ModelImportException {
        Objects.requireNonNull(request);
        try(var transaction=new ImportTransaction()){
            request.cancellation().check();
            InputSnapshot.Snapshot snapshot;
            try{snapshot=InputSnapshot.read(request,request.source().entry(),request.source().resolver());}
            catch(InputSnapshot.InputLimitException limit){throw failure(request,ImportErrorCode.INPUT_LIMIT,limit);}
            catch(IOException source){throw failure(request,ImportErrorCode.SOURCE_IO,source);}
            try(snapshot){
                byte[] bytes=snapshot.bytes();
                // The selected adapter re-opens the entry, so replay these exact bytes for it rather
                // than asking the resolver for a second stream it may not be able to produce.
                ResourceResolver replay=key->key.equals(request.source().entry())
                        ?new ByteArrayInputStream(bytes):request.source().resolver().open(key);
                ResourceResolver replayDomain = replay;
                if (request.source().resolver() instanceof ResourceCatalog catalog)
                    replayDomain = ResourceCatalog.of(catalog.entries(),replay);
                var source=new ModelSource(request.source().identity(),request.source().entry(),replayDomain);
                var replayRequest=new ImportRequest(source,request.hint(),request.policy(),request.budget(),
                        request.cancellation(),request.sourceProfile(),request.actionProfile());
                var adapter=select(request,replayRequest,bytes);
                if(adapter==null)throw failure(request,ImportErrorCode.UNSUPPORTED_FORMAT,null);
                transaction.retain(snapshot.retain());
                var imported=adapter.importModel(replayRequest);
                transaction.retain(imported);
                for(var model:imported.models())transaction.add(model.key(),model.asset());
                for(var diagnostic:imported.diagnostics())transaction.diagnostic(diagnostic);
                transaction.resources(imported.resources());
                request.cancellation().check();
                return transaction.finish(imported.summary().orElse(null));
            }
        }catch(ModelImportException failure){throw failure;}
        catch(CancellationException cancelled){throw failure(request,ImportErrorCode.CANCELLED,cancelled);}
        catch(ResourceBudgetExceededException exhausted){throw failure(request,ImportErrorCode.BUDGET_EXCEEDED,exhausted);}
        catch(DecodeLimitException limited){throw failure(request,limited.code(),limited);}
        catch(IOException invalid){
            for(Throwable cause=invalid;cause!=null;cause=cause.getCause())if(cause instanceof ResourceBudgetExceededException)
                throw failure(request,ImportErrorCode.BUDGET_EXCEEDED,invalid);
            throw failure(request,ImportErrorCode.MALFORMED_INPUT,invalid);
        }
        catch(IllegalArgumentException invalid){throw failure(request,ImportErrorCode.MALFORMED_INPUT,invalid);}
        catch(RuntimeException internal){throw failure(request,ImportErrorCode.INTERNAL,internal);}
    }

    /**
     * Picks the adapter that owns this entry.
     *
     * <p>An explicit hint means the caller already decided, so only the adapters that claim that hint
     * are considered, and their own {@code accepts} still has the last word on whether the bytes look
     * like the format. {@link FormatHint#AUTO} asks every adapter's content probe against a single
     * shared parse of the document.
     */
    private ModelFormatAdapter select(ImportRequest request,ImportRequest replayRequest,byte[] bytes)throws IOException {
        FormatHint hint=request.hint();
        if(hint!=FormatHint.AUTO){
            for(var adapter:adapters){
                if(!adapter.supports(hint))continue;
                if(adapter.accepts(hint,request.source().entry(),
                        java.nio.ByteBuffer.wrap(bytes,0,Math.min(bytes.length,64)).slice().asReadOnlyBuffer()))
                    return adapter;
            }
            return null;
        }
        try(var probe=JsonKeys.of(replayRequest,bytes)){
            for(var adapter:adapters){
                if(!adapter.supports(FormatHint.AUTO))continue;
                if(adapter.acceptsDocument(replayRequest,bytes,probe))return adapter;
            }
        }
        return null;
    }
    private static void addIfAbsent(List<ModelFormatAdapter> registered,Class<?> type,
                                    java.util.function.Supplier<ModelFormatAdapter> factory){
        for(var adapter:registered)if(type.isInstance(adapter))return;
        registered.add(factory.get());
    }
    private static ModelImportException failure(ImportRequest request,ImportErrorCode code,Throwable cause){
        String text=code.name();if(cause!=null&&cause.getMessage()!=null&&!cause.getMessage().isBlank())text+=": "+cause.getMessage();
        if(text.length()>2048)text=text.substring(0,2048);
        return new ModelImportException(new ImportDiagnostic(ImportDiagnostic.Severity.ERROR,code,request.source().entry(),-1,text),cause);
    }
}
