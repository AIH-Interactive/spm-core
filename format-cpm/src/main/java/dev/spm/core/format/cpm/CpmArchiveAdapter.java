package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.format.common.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Handles directory-style CPM packages in a ZIP, without extraction to the filesystem. */
public final class CpmArchiveAdapter extends StaticCpmAdapter {
    @Override public String formatId() { return "cpm-archive"; }
    @Override public boolean supports(FormatHint hint) { return hint==FormatHint.AUTO; }
    @Override public boolean accepts(FormatHint hint,ResourceKey entry,ByteBuffer prefix) {
        int i=prefix.position();
        return supports(hint) && entry.path().toLowerCase(Locale.ROOT).endsWith(".zip")
                && prefix.remaining()>=4 && prefix.get(i)==80 && prefix.get(i+1)==75
                && prefix.get(i+2)==3 && prefix.get(i+3)==4;
    }

    @Override public boolean acceptsDocument(ImportRequest request,byte[] bytes,DocumentProbe probe) {
        if (!accepts(request.hint(),request.source().entry(),ByteBuffer.wrap(bytes))) return false;
        // Probe only the central directory. Never inflate an unrelated archive during selection.
        var buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int end=endOffset(bytes);
        if (end<0) return false;
        int pos=buf.getInt(end+16);
        if (pos<0 || end-pos!=buf.getInt(end+12)) return false;
        int count=Short.toUnsignedInt(buf.getShort(end+10));
        for(int i=0;i<count;i++) {
            request.cancellation().check();
            if (end-pos<46 || buf.getInt(pos)!=0x02014b50) return false;
            int len=Short.toUnsignedInt(buf.getShort(pos+28));
            int span=46+len+Short.toUnsignedInt(buf.getShort(pos+30))+Short.toUnsignedInt(buf.getShort(pos+32));
            if (span>end-pos) return false;
            if (len>=10 && (len==10 || bytes[pos+46+len-11]=='/') &&
                    new String(bytes,pos+46+len-10,10,StandardCharsets.US_ASCII).equals("model.json")) return true;
            pos+=span;
        }
        return false;
    }

    private static int endOffset(byte[] data) {
        for (int i=data.length-22;i>=Math.max(0,data.length-65557);i--)
            if (data[i]==80 && data[i+1]==75 && data[i+2]==5 && data[i+3]==6 &&
                    data.length-i-22==((data[i+20]&255) | (data[i+21]&255)<<8)) return i;
        return -1;
    }

    @Override String previewWarning() { return "Static CPM archive preview. No dynamic behavior evaluated."; }

    @Override ModelDocument decode(ImportRequest request,CpmPackage unused,BoundedJson.Quota quota,
                                   ImportTransaction tx) throws IOException {
        var source=request.source();
        var files=new HashMap<String,byte[]>();
        try(var snapshot=InputSnapshot.read(request,source.entry(),source.resolver())) {
            unpack(snapshot.bytes(),files,quota,false);
        } catch(InputSnapshot.InputLimitException e) {
            throw CpmPackage.failure(source.entry(),ImportErrorCode.INPUT_LIMIT,e.getMessage(),e);
        }
        String root=null;
        for (String name:files.keySet()) {
            if (!name.equals("model.json") && !name.endsWith("/model.json")) continue;
            if (root!=null) throw new IOException("Ambiguous CPM package roots");
            root=name;
        }
        if (root==null) throw new IOException("Missing model.json");
        String dir=root.substring(0,root.length()-10);
        var keys=new HashSet<ResourceKey>();
        for (String name:files.keySet()) if (name.startsWith(dir)) keys.add(new ResourceKey(name));
        var catalog=ResourceCatalog.of(keys,key->new ByteArrayInputStream(files.get(key.path())));
        var entry=new ResourceKey(root);
        var nested=new ImportRequest(new ModelSource(source.identity(),entry,catalog),FormatHint.AUTO,
                request.policy(),request.budget(),request.cancellation(),request.sourceProfile(),request.actionProfile());
        tx.resources(catalog);
        var pack=new CpmPackage(nested,quota);
        var doc=pack.read(entry);
        if (doc.containsKey("bones") && doc.containsKey("parts")) throw new IOException("Ambiguous CPM series");
        StaticCpmAdapter adapter;
        if (doc.containsKey("parts")) adapter=new CpmRemakeAdapter();
        else if (CpmLegacyAdapter.isDefault(doc)) adapter=new CpmLegacyAdapter();
        else if (doc.containsKey("bones") && (doc.containsKey("modelId") || doc.containsKey("tickVars") ||
                doc.get("bones") instanceof ModelDocument.JsonArray bones && !bones.values().isEmpty() &&
                bones.values().get(0) instanceof ModelDocument.JsonObject bone && bone.containsKey("id")))
            adapter=new CpmLegacyAdapter();
        else throw CpmPackage.failure(entry,ImportErrorCode.UNSUPPORTED_FORMAT,"Not a CPM package",null);
        return adapter.decode(nested,pack,quota,tx);
    }

    static void unpack(byte[] data, Map<String,byte[]> files, BoundedJson.Quota quota, boolean project) throws IOException {
        if (endOffset(data)<0) throw new IOException("Missing project archive end");
        quota.charge(16384);
        var names = new HashSet<String>();
        byte[] buf = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (ZipEntry entry; (entry=zip.getNextEntry())!=null;) {
                quota.cancellation.check();
                if (names.size()>=quota.policy.maxEntries())
                    throw new DecodeLimitException(ImportErrorCode.RESOURCE_LIMIT,"Project entry limit");
                String name = entry.getName();
                if (name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>quota.policy.maxStringBytes())
                    throw new DecodeLimitException(ImportErrorCode.STRING_LIMIT,"Project entry name too long");
                if (entry.isDirectory()) name = name.substring(0,name.length()-1);
                name = new ResourceKey(name).path();
                quota.charge(256L+4L*name.length());
                if (!names.add(name.toLowerCase(Locale.ROOT))) throw new IOException("Duplicate project entry");
                boolean keep = !entry.isDirectory() && (!project || name.equals("config.json") || name.equals("skin.png")
                        || name.equals("anim_enc.json")
                        || name.startsWith("animations/") && name.toLowerCase(Locale.ROOT).endsWith(".json"));
                var output = keep ? new ByteArrayOutputStream() : null;
                for (int n; (n=zip.read(buf))!=-1;) {
                    quota.charge((keep ? 4L : 1L)*n);
                    if (keep) output.write(buf,0,n);
                }
                if (keep) files.put(name,output.toByteArray());
            }
        }
    }

}
