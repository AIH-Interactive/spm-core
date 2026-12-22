package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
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
            CpmArchiveAdapter.unpack(snapshot.bytes(),files,quota,true);
        } catch (InputSnapshot.InputLimitException e) {
            throw CpmPackage.failure(source.entry(),ImportErrorCode.INPUT_LIMIT,e.getMessage(),e);
        }
        byte[] config = files.get("config.json");
        if (config==null) throw new IOException("No project config.json");
        JsonObject root = BoundedJson.read(config,quota);
        if (number(root.get("version"))!=1)
            throw CpmPackage.failure(source.entry(),ImportErrorCode.UNSUPPORTED_FEATURE,"Unknown CPM project version",null);
        var boxes = new StaticBoxes(quota);
        int[] counter = {0}, cubes = {0};
        for (var value : list(root,"elements")) {
            var element = object(value);
            if (!(element.get("id") instanceof JsonString id) || id.value().isBlank())
                throw new IOException("Missing CPM element id");
            String name = counter[0]++ + "/" + id.value();
            double[] pos = xyz(element,"pos",0);
            boxes.bone(name,null,pivot(pos),angles(element),!flag(element,"show",true),List.of());
            children(element,name,pos,boxes,counter,cubes,quota);
        }
        var geometry = new CpmGeometry(quota);
        JsonObject size = root.containsKey("skinSize") ? object(root.get("skinSize")) : null;
        double width = size==null ? 64 : number(size.get("x"));
        double height = size==null ? 64 : number(size.get("y"));
        boxes.append(geometry,width,height,files.containsKey("skin.png") ? new ResourceKey("skin.png") : null);
        JsonObject animationRegistry = ModernProjectAnimations.decode(files, root, quota);
        JsonObject metadata = animationRegistry == null ? root : root.with("animations", animationRegistry);
        tx.resources(key -> {
            if (!key.path().equals("skin.png") || !files.containsKey("skin.png"))
                throw new FileNotFoundException(key.path());
            return new ByteArrayInputStream(files.get("skin.png"));
        });
        return geometry.finish(source.identity(),formatId(),metadata);
    }

    private static void children(JsonObject node, String parent, double[] base, StaticBoxes boxes,
                                 int[] counter, int[] cubes, BoundedJson.Quota quota) throws IOException {
        for (var raw : list(node,"children")) {
            quota.cancellation.check();
            var child = object(raw);
            // Root ordinals keep their historical global numbering; cube ids are their own
            // zero-based sequence, matching ModernSession's cube/<index> -> 10+index lookup.
            String id = "cube/" + cubes[0]++;
            counter[0]++;
            double[] pos = xyz(child,"pos",0), offset = xyz(child,"offset",0), size = xyz(child,"size",1);
            for (int i=0;i<3;i++) pos[i]+=base[i];
            var origin = vector(-pos[0]-offset[0]-size[0],pos[1]+offset[1],pos[2]+offset[2]);
            double u = child.containsKey("u") ? number(child.get("u")) : 0;
            double v = child.containsKey("v") ? number(child.get("v")) : 0;
            double inflate = child.containsKey("mcScale") ? number(child.get("mcScale")) : 0;
            var cube = boxes.box(origin,size,vector(u,v),inflate,flag(child,"mirror",false));
            boxes.bone(id,parent,pivot(pos),angles(child),false,List.of(cube));
            children(child,id,pos,boxes,counter,cubes,quota);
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
