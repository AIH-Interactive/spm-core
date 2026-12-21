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

    double[] imageSize(ResourceKey key) throws IOException {
        if (entries++>=request.policy().maxEntries())
            throw failure(key,ImportErrorCode.RESOURCE_LIMIT,"Too many package entries",null);
        try (var snapshot=InputSnapshot.read(request,key,request.source().resolver())) {
            byte[] image=snapshot.bytes();
            if (image.length>remaining) throw failure(key,ImportErrorCode.INPUT_LIMIT,"Package size exceeded",null);
            remaining-=image.length;
            var buf=java.nio.ByteBuffer.wrap(image);
            int w,h;
            if (image.length>=33 && buf.getLong(0)==0x89504e470d0a1a0aL &&
                    buf.getInt(8)==13 && buf.getInt(12)==0x49484452) {
                w=buf.getInt(16); h=buf.getInt(20);
            } else if (image.length>=54 && buf.getShort(0)==0x424d) {
                buf.order(java.nio.ByteOrder.LITTLE_ENDIAN);
                w=buf.getInt(18); h=Math.abs(buf.getInt(22));
            } else if (image.length>=4 && buf.getShort(0)==(short)0xffd8) {
                w=h=0;
                for(int offset=2;offset<=image.length-4;) {
                    request.cancellation().check();
                    if (image[offset++]!=(byte)255) break;
                    while(offset<image.length && image[offset]==(byte)255) offset++;
                    if(offset>image.length-3) break;
                    int marker=image[offset++]&255, size=Short.toUnsignedInt(buf.getShort(offset));
                    if(size<2 || size>image.length-offset || marker==218 || marker==217) break;
                    if(marker>=192 && marker<=195 && size>=8) {
                        h=Short.toUnsignedInt(buf.getShort(offset+3));
                        w=Short.toUnsignedInt(buf.getShort(offset+5));
                        break;
                    }
                    offset+=size;
                }
            } else throw failure(key,ImportErrorCode.UNSUPPORTED_FEATURE,"Unknown image header",null);
            if (w<=0 || h<=0) throw failure(key,ImportErrorCode.MALFORMED_INPUT,"Invalid image size",null);
            if ((long)w*h>request.policy().maxExpandedBytes()/4)
                throw failure(key,ImportErrorCode.EXPANDED_LIMIT,"Image dimensions exceed limit",null);
            return new double[]{w,h};
        }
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
