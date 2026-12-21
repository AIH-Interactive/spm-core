package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import static dev.spm.core.format.cpm.StaticBoxes.*;

/** Legacy local coordinates are accumulated only for the static bind pose. */
public final class CpmLegacyAdapter extends StaticCpmAdapter {
    @Override public String formatId() { return "cpm-legacy"; }
    @Override public boolean supports(FormatHint hint) { return hint==FormatHint.AUTO; }
    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        return supports(hint) && (entry.path().equals("model.json") || entry.path().endsWith("/model.json"))
                && JsonKeys.startsWithObject(prefix);
    }

    @Override public boolean acceptsDocument(ImportRequest request, byte[] bytes, DocumentProbe probe) {
        if (!accepts(request.hint(),request.source().entry(),ByteBuffer.wrap(bytes,0,Math.min(64,bytes.length)))
                || !probe.hasKey("bones") || probe.hasKey("parts")) return false;
        if (probe.hasKey("modelId") || probe.hasKey("tickVars") || probe.hasKey("fpList")) return true;
        if (!(probe instanceof JsonKeys keys)) return false;
        return keys.document().get("bones") instanceof JsonArray bones && !bones.values().isEmpty()
                && bones.values().get(0) instanceof JsonObject first && first.containsKey("id")
                && (first.containsKey("boxes") || first.containsKey("quads"));
    }

    @Override String previewWarning() {
        return "Legacy static boxes only. Player anchors, expressions, physics and runtime effects are not evaluated.";
    }

    @Override ModelDocument decode(ImportRequest request, CpmPackage pack, BoundedJson.Quota quota,
                                   ImportTransaction tx) throws IOException {
        var root = pack.read(request.source().entry());
        if (root.containsKey("parts")) throw new IOException("Mixed Legacy and Remake definitions");
        var boxes = new StaticBoxes(quota);
        var origins = new HashMap<String,double[]>();
        double[] dimensions = root.containsKey("textureSize") ? vector(root.get("textureSize"),2) : null;
        ResourceKey texture = root.get("texture") instanceof JsonString t ? pack.sibling(t.value()) : null;
        for (var raw : list(root,"bones")) {
            quota.cancellation.check();
            var bone = object(raw);
            if (!(bone.get("id") instanceof JsonString id) || id.value().isBlank())
                throw new IOException("Missing Legacy bone ID");
            String parent = null;
            double[] p = bone.containsKey("position") ? vector(bone.get("position"),3) : new double[3];
            if (bone.containsKey("parent")) {
                if (!(bone.get("parent") instanceof JsonString ref)) throw new IOException("Invalid parent");
                parent = ref.value();
                double[] base = origins.get(parent);
                if (base==null) throw unsupported(request,"External or forward Legacy parent");
                for (int i=0;i<3;i++) p[i]+=base[i];
            }
            if (origins.putIfAbsent(id.value(),p)!=null) throw new IOException("Duplicate Legacy bone ID");
            if (bone.get("texture") instanceof JsonString textureName) {
                var local = pack.sibling(textureName.value());
                if (texture!=null && !texture.equals(local)) throw unsupported(request,"Multiple Legacy textures");
                texture = local;
            }
            if (bone.containsKey("textureSize")) {
                var size = vector(bone.get("textureSize"),2);
                if (dimensions!=null && !Arrays.equals(size,dimensions)) throw unsupported(request,"Multiple texture grids");
                dimensions = size;
            }
            if (!list(bone,"quads").isEmpty()) throw unsupported(request,"Legacy quad");
            if ((bone.containsKey("rotation") && !Arrays.equals(vector(bone.get("rotation"),3),new double[3])) ||
                    (bone.containsKey("scale") && !Arrays.equals(vector(bone.get("scale"),3),new double[]{1,1,1})))
                throw unsupported(request,"Legacy rotation or scale");
            var cubes = new ArrayList<JsonValue>();
            for (var value : list(bone,"boxes")) {
                var box = object(value);
                var c = vector(box.get("coordinates"),6);
                var uv = vector(box.get("textureOffset"),2);
                cubes.add(boxes.box(vector(p[0]+c[0],-p[1]-c[1]-c[4],p[2]+c[2]-c[5]),
                        new double[]{c[3],c[4],c[5]},vector(uv),
                        box.containsKey("sizeAdd") ? number(box.get("sizeAdd")) : 0,flag(box,"mirror",false)));
            }
            boxes.bone(id.value(),parent,vector(p[0],-p[1],p[2]),vector(0,0,0),
                    !flag(bone,"visible",true),cubes);
        }
        if (dimensions==null) throw unsupported(request,"Inherited image size required");
        var result = new CpmGeometry(quota);
        boxes.append(result,dimensions[0],dimensions[1],texture);
        return result.finish(request.source().identity(),formatId(),root);
    }

    private static ModelImportException unsupported(ImportRequest request, String feature) {
        return CpmPackage.failure(request.source().entry(),ImportErrorCode.UNSUPPORTED_FEATURE,feature,null);
    }
}
