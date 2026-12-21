package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.format.common.BoundedJson;
import dev.spm.core.format.common.InputSnapshot;
import java.io.IOException;
import java.util.*;

/** One encoded byte limit, entry count and construction quota across all parts. */
final class CpmPackage {
    private final ImportRequest request;
    private final BoundedJson.Quota quota;
    private final String directory;
    private long remaining;
    private int entries;
    private JsonObject root;

    CpmPackage(ImportRequest request, BoundedJson.Quota quota) {
        this.request = request;
        this.quota = quota;
        remaining = request.policy().maxInputBytes();
        String path = request.source().entry().path();
        directory = path.substring(0,path.lastIndexOf('/')+1);
    }

    static boolean relaxedProbe(ImportRequest request,byte[] bytes,String marker) {
        try(var quota=new BoundedJson.Quota(request.policy(),request.budget(),request.cancellation())) {
            var root=BoundedJson.readCpm(bytes,quota);
            return root.containsKey(marker) && (marker.equals("bones")?root.containsKey("modelId"):
                    root.containsKey("skeleton") || root.containsKey("accessory"));
        } catch (IOException e) {return false;}
    }

    ResourceKey sibling(String name) throws IOException {
        quota.charge(96L+4L*(directory.length()+name.length()));
        var relative = new ResourceKey(name);
        return new ResourceKey(directory + relative.path());
    }

    private Map<String,ResourceKey> aliases;
    private final Set<String> ambiguous=new HashSet<>();

    ResourceKey image(String name) throws IOException {
        var exact=sibling(name);
        int dot=name.lastIndexOf('.');
        boolean extension=dot>=0 && imageType(name.substring(dot+1));
        if (!(request.source().resolver() instanceof ResourceCatalog catalog))
            return extension?exact:sibling(name+".png");
        if (extension && catalog.entries().contains(exact)) return exact;
        if (aliases==null) {
            aliases=new HashMap<>();
            if (catalog.entries().size()>request.policy().maxEntries())
                throw new IOException("Image catalog exceeds entry limit");
            for (var file:catalog.entries()) {
                request.cancellation().check();
                if (!file.path().startsWith(directory)) continue;
                String path=file.path().substring(directory.length());
                int ext=path.lastIndexOf('.');
                if (ext<=0 || !imageType(path.substring(ext+1))) continue;
                quota.charge(1024L+32L*path.length());
                String stem=path.substring(0,ext);
                int leaf=path.lastIndexOf('/')+1;
                if (leaf>=ext) continue;
                String local=stem.substring(leaf);
                for (String key:List.of(path,stem,path.substring(leaf),local,local.substring(local.lastIndexOf('.')+1))) {
                    String lower=key.toLowerCase(Locale.ROOT);
                    var old=aliases.putIfAbsent(lower,file);
                    if(old!=null && !old.equals(file)) ambiguous.add(lower);
                }
            }
        }
        String symbol=name.toLowerCase(Locale.ROOT);
        if (ambiguous.contains(symbol)) throw new IOException("Ambiguous CPM image alias");
        var match=aliases.get(symbol);
        return match==null?(extension?exact:sibling(name+".png")):match;
    }

    private static boolean imageType(String extension) {
        return switch(extension.toLowerCase(Locale.ROOT)) {
            case "jpg","jpeg","png","bmp" -> true;
            default -> false;
        };
    }

    JsonObject read(ResourceKey key) throws ModelImportException {
        boolean main = key.equals(request.source().entry());
        if (main && root!=null) return root;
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
                var document = BoundedJson.readCpm(snapshot.bytes(),quota);
                if (main) root = document;
                return document;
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
