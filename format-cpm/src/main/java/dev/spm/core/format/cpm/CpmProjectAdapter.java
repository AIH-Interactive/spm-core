package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.*;
import static dev.spm.core.format.cpm.StaticBoxes.*;

/** Static version-one project reader. Archive contents stay within the model's resource domain. */
public final class CpmProjectAdapter extends StaticCpmAdapter {
    @Override public String formatId() { return "cpm-modern"; }
    @Override public boolean supports(FormatHint hint) { return hint==FormatHint.AUTO; }

    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        int p = prefix.position();
        return supports(hint) && entry.path().toLowerCase(Locale.ROOT).endsWith(".cpmproject")
                && prefix.remaining()>=4 && prefix.get(p)=='P' && prefix.get(p+1)=='K'
                && prefix.get(p+2)==3 && prefix.get(p+3)==4;
    }

    @Override String previewWarning() {
        return "Project preview contains local custom cubes only. Vanilla geometry, anchor poses, effects and animations are not rendered.";
    }

    @Override ModelDocument decode(ImportRequest request, CpmPackage pack, BoundedJson.Quota quota,
                                   ImportTransaction tx) throws IOException {
        var source = request.source();
        var files = new HashMap<String,byte[]>();
        try (var snapshot = InputSnapshot.read(request,source.entry(),source.resolver())) {
            unpack(snapshot.bytes(),files,quota);
        } catch (InputSnapshot.InputLimitException e) {
            throw CpmPackage.failure(source.entry(),ImportErrorCode.INPUT_LIMIT,e.getMessage(),e);
        }
        byte[] config = files.get("config.json");
        if (config==null) throw new IOException("No project config.json");
        JsonObject root = BoundedJson.read(config,quota);
        if (number(root.get("version"))!=1)
            throw CpmPackage.failure(source.entry(),ImportErrorCode.UNSUPPORTED_FEATURE,"Unknown CPM project version",null);
        var boxes = new StaticBoxes(quota);
        int[] counter = {0};
        for (var value : list(root,"elements")) {
            var element = object(value);
            if (!(element.get("id") instanceof JsonString id) || id.value().isBlank())
                throw new IOException("Missing CPM element id");
            String name = counter[0]++ + "/" + id.value();
            double[] pos = xyz(element,"pos",0);
            boxes.bone(name,null,pivot(pos),angles(element),!flag(element,"show",true),List.of());
            children(element,name,pos,boxes,counter,quota);
        }
        var geometry = new CpmGeometry(quota);
        JsonObject size = root.containsKey("skinSize") ? object(root.get("skinSize")) : null;
        double width = size==null ? 64 : number(size.get("x"));
        double height = size==null ? 64 : number(size.get("y"));
        boxes.append(geometry,width,height,files.containsKey("skin.png") ? new ResourceKey("skin.png") : null);
        tx.resources(key -> {
            if (!key.path().equals("skin.png") || !files.containsKey("skin.png"))
                throw new FileNotFoundException(key.path());
            return new ByteArrayInputStream(files.get("skin.png"));
        });
        return geometry.finish(source.identity(),formatId(),root);
    }

    private static void unpack(byte[] data, Map<String,byte[]> files, BoundedJson.Quota quota) throws IOException {
        // ZipInputStream alone also accepts a truncated archive with no central directory.
        boolean complete = false;
        for (int i=data.length-22; i>=Math.max(0,data.length-65557); i--) {
            if (data[i]==80 && data[i+1]==75 && data[i+2]==5 && data[i+3]==6 &&
                    data.length-i-22==((data[i+20]&255) | (data[i+21]&255)<<8)) {
                complete = true;
                break;
            }
        }
        if (!complete) throw new IOException("Missing project archive end");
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
                boolean keep = !entry.isDirectory() && (name.equals("config.json") || name.equals("skin.png"));
                var output = keep ? new ByteArrayOutputStream() : null;
                for (int n; (n=zip.read(buf))!=-1;) {
                    quota.charge((keep ? 4L : 1L)*n);
                    if (keep) output.write(buf,0,n);
                }
                if (keep) files.put(name,output.toByteArray());
            }
        }
    }

    private static void children(JsonObject node, String parent, double[] base, StaticBoxes boxes,
                                 int[] counter, BoundedJson.Quota quota) throws IOException {
        for (var raw : list(node,"children")) {
            quota.cancellation.check();
            var child = object(raw);
            String id = "cube/" + counter[0]++;
            double[] pos = xyz(child,"pos",0), offset = xyz(child,"offset",0), size = xyz(child,"size",1);
            for (int i=0;i<3;i++) pos[i]+=base[i];
            var origin = vector(-pos[0]-offset[0]-size[0],pos[1]+offset[1],pos[2]+offset[2]);
            double u = child.containsKey("u") ? number(child.get("u")) : 0;
            double v = child.containsKey("v") ? number(child.get("v")) : 0;
            double inflate = child.containsKey("mcScale") ? number(child.get("mcScale")) : 0;
            var cube = boxes.box(origin,size,vector(u,v),inflate,flag(child,"mirror",false));
            boxes.bone(id,parent,pivot(pos),angles(child),false,List.of(cube));
            children(child,id,pos,boxes,counter,quota);
        }
    }

    private static double[] xyz(JsonObject obj, String field, double fallback) throws IOException {
        if (!obj.containsKey(field)) return new double[]{fallback,fallback,fallback};
        var coords = object(obj.get(field));
        return new double[]{number(coords.get("x")),number(coords.get("y")),number(coords.get("z"))};
    }

    private static JsonArray angles(JsonObject obj) throws IOException {
        double[] v = xyz(obj,"rotation",0);
        return vector(-v[0],-v[1],v[2]);
    }

    private static JsonArray pivot(double[] pos) { return vector(-pos[0],pos[1],pos[2]); }
}
