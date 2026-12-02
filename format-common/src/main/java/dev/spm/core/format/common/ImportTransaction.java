package dev.spm.core.format.common;

import dev.spm.core.api.*;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Transactional ownership glue shared by every format adapter; never copies a model or texture payload.
 *
 * <p>An import that fails must not publish half a result: the transaction holds every owner it was
 * given, and {@link #close()} releases them unless {@link #finish()} already handed them to an
 * {@link ImportResult}. It lives in {@code format-common} rather than in the orchestrator so a format
 * module can build its own result without depending on the parser.
 */
public final class ImportTransaction implements AutoCloseable {
    private final SharedState state=new SharedState();
    private final List<ImportResult.Model> models=new ArrayList<>();
    private final List<ModelDocument> documents=new ArrayList<>();
    private final List<ImportDiagnostic> diagnostics=new ArrayList<>();
    private ResourceResolver resolver=key->{throw new IOException("Unknown imported resource: "+key.path());};
    private boolean published;
    /** Keeps an owner alive until the published result is closed. */
    public void retain(AutoCloseable owner){
        Objects.requireNonNull(owner);
        try{state.retain(owner);}catch(RuntimeException|Error failure){
            try{owner.close();}catch(Exception|Error cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    /** Adds a document that shares the transaction's ownership. */
    public void add(String key,ModelDocument document){
        add(key,document,null,SkinState.rest());
    }
    /**
     * Adds an asset's document under the given variant key.
     *
     * <p>The source asset is retained as well: it owns the credits its decoder transferred into it,
     * and copying only its document would leave those credits charged to the caller's budget for the
     * lifetime of the process. Retaining it means the credits come back when the result closes.
     */
    public void add(String key,ModelAsset asset){
        retain(asset);
        add(key,asset.document(),asset.skinningRig().orElse(null),asset.defaultSkinState());
    }
    private void add(String key,ModelDocument document,SkinningRig rig,SkinState defaultState){
        Runnable release=state.pin();
        try{
            models.add(new ImportResult.Model(key,new ModelAsset(document,rig,defaultState,List.of(),release)));
            documents.add(document);
        }
        catch(RuntimeException|Error failure){release.run();throw failure;}
    }
    /** Documents added so far, in order; used to describe the result before it is published. */
    public List<ModelDocument> documents(){return List.copyOf(documents);}
    /** Records one non-fatal note about this import. */
    public void diagnostic(ImportDiagnostic value){diagnostics.add(Objects.requireNonNull(value));}
    /** Sets the resolver published with the result; every open stream keeps the result alive. */
    public void resources(ResourceResolver resolver){this.resolver=Objects.requireNonNull(resolver);}
    /** Publishes the result without a summary; equivalent to {@code finish(null)}. */
    public ImportResult finish(){
        return finish(null);
    }
    /**
     * Publishes the result and takes ownership of everything retained.
     *
     * @param summary packaging and capability facts, or {@code null} when the adapter does not report them
     */
    public ImportResult finish(ModelSummary summary){
        var resourceSource=resolver;
        ResourceResolver guarded=key->{
            Runnable release=state.pin();
            try{
                InputStream input=Objects.requireNonNull(resourceSource.open(key));
                return new FilterInputStream(input){
                    private boolean closed;
                    @Override public synchronized void close() throws IOException{
                        if(closed)return;closed=true;
                        try{super.close();}finally{release.run();}
                    }
                };
            }catch(IOException|RuntimeException|Error failure){release.run();throw failure;}
        };
        ResourceResolver publishedResources=guarded;
        if(resourceSource instanceof ResourceCatalog catalog) {
            publishedResources=new ResourceCatalog() {
                @Override public java.util.Set<ResourceKey> entries() {
                    Runnable release=state.pin();
                    try{return java.util.Set.copyOf(catalog.entries());}finally{release.run();}
                }
                @Override public InputStream open(ResourceKey key)throws IOException {return guarded.open(key);}
            };
        }
        var result=new ImportResult(models,diagnostics,publishedResources,state::release,summary);
        published=true;return result;
    }
    @Override public void close(){
        if(published)return;
        try{for(var model:models)model.asset().close();}finally{state.release();}
        published=true;
    }
    private static final class SharedState {
        private List<AutoCloseable> owners=new ArrayList<>();
        private int references=1;
        synchronized void retain(AutoCloseable owner){if(owners==null)throw new IllegalStateException("Import retired");owners.add(Objects.requireNonNull(owner));}
        synchronized Runnable pin(){
            if(references==0)throw new IllegalStateException("Import retired");
            if(references==Integer.MAX_VALUE)throw new IllegalStateException("Too many import leases");
            var once=new java.util.concurrent.atomic.AtomicBoolean();
            Runnable release=()->{if(once.compareAndSet(false,true))release();};references++;return release;
        }
        void release(){
            List<AutoCloseable> retired;
            synchronized(this){if(references==0)return;if(--references!=0)return;retired=owners;owners=null;}
            Throwable failure=null;
            for(int i=retired.size()-1;i>=0;i--)try{retired.get(i).close();}catch(Exception|Error problem){if(failure==null)failure=problem;else failure.addSuppressed(problem);}
            if(failure instanceof Error fatal)throw fatal;
            if(failure!=null)throw new IllegalStateException("Imported resource cleanup failed",failure);
        }
    }
}
