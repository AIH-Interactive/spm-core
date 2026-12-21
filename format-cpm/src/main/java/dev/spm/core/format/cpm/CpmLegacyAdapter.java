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

    private static double[] bindVector(JsonObject bone, String key, double fallback) throws IOException {
        var values=list(bone,key);
        double[] out={fallback,fallback,fallback};
        if (!bone.containsKey(key)) return out;
        if (values.size()!=3) throw new IOException("Invalid " + key);
        for (int i=0;i<3;i++) if (!(values.get(i) instanceof JsonString)) out[i]=number(values.get(i));
        return out;
    }

    @Override String previewWarning() {
        return "Legacy static boxes only. Player anchors, expressions, physics and runtime effects are not evaluated.";
    }

    @Override ModelDocument decode(ImportRequest request, CpmPackage pack, BoundedJson.Quota quota,
                                   ImportTransaction tx) throws IOException {
        var root = pack.read(request.source().entry());
        if (root.containsKey("parts")) throw new IOException("Mixed Legacy and Remake definitions");
        var boxes = new StaticBoxes(quota);
        var layers=new ArrayList<LegacyLayers.Layer>();
        var images=new HashMap<ResourceKey,double[]>();
        var origins = new HashMap<String,double[]>();
        var anchors = new LinkedHashMap<String,double[]>();
        double[] dimensions = root.containsKey("textureSize") ? vector(root.get("textureSize"),2) : null;
        ResourceKey texture = root.get("texture") instanceof JsonString t ? pack.sibling(t.value()) : null;
        for (var raw : list(root,"bones")) {
            quota.cancellation.check();
            var bone = object(raw);
            if (!(bone.get("id") instanceof JsonString id) || id.value().isBlank())
                throw new IOException("Missing Legacy bone ID");
            String parent = null;
            double[] p = bindVector(bone,"position",0);
            if (bone.containsKey("parent")) {
                if (!(bone.get("parent") instanceof JsonString ref)) throw new IOException("Invalid parent");
                if (!ref.value().equals("none")) {
                    parent = ref.value();
                    double[] base = origins.get(parent);
                    if (base==null) {
                        base = anchor(parent,root);
                        anchors.putIfAbsent(parent,base);
                    }
                    for (int i=0;i<3;i++) p[i]+=base[i];
                }
            }
            if (origins.putIfAbsent(id.value(),p)!=null) throw new IOException("Duplicate Legacy bone ID");
            var local=bone.get("texture") instanceof JsonString image?pack.sibling(image.value()):texture;
            var grid=bone.containsKey("textureSize")?vector(bone.get("textureSize"),2):dimensions;
            if (grid==null && local!=null) {
                grid=images.get(local);
                if (grid==null) {grid=pack.imageSize(local);images.put(local,grid);}
            }
            if (grid!=null && dimensions==null && Objects.equals(texture,local)) dimensions=grid;
            layers.add(grid==null?null:new LegacyLayers.Layer(local,grid[0],grid[1]));
            double[] angles = bindVector(bone,"rotation",0);
            var cubes = new ArrayList<JsonValue>();
            for (var value : list(bone,"boxes")) {
                var box = object(value);
                var c = vector(box.get("coordinates"),6);
                var uv = vector(box.get("textureOffset"),2);
                cubes.add(boxes.box(vector(p[0]+c[0],-p[1]-c[1]-c[4],p[2]+c[2]-c[5]),
                        new double[]{c[3],c[4],c[5]},vector(uv),
                        box.containsKey("sizeAdd") ? number(box.get("sizeAdd")) : 0,flag(box,"mirror",false)));
            }
            for (var value : list(bone,"quads")) {
                var quad=object(value);
                var c=vector(quad.get("coordinates"),5);
                var uv=vector(quad.get("textureOffset"),2);
                if (c[3]<0 || c[4]<0) throw new IOException("Negative quad size");
                double extra=quad.containsKey("sizeAdd") ? number(quad.get("sizeAdd")) : 0;
                quota.charge(2048);
                var face=new JsonObject(Map.of("uv",vector(uv),"uv_size",vector(c[3],c[4])));
                cubes.add(new JsonObject(Map.of(
                        "origin",vector(p[0]+c[0]-extra,-p[1]-c[1]-c[4]-extra,p[2]+c[2]),
                        "size",vector(c[3]+2*extra,c[4]+2*extra,0),
                        "uv",new JsonObject(Map.of("south",face)))));
            }
            boolean hidden=bone.get("visible") instanceof JsonBoolean visible && !visible.value();
            boxes.bone(id.value(),parent,vector(p[0],-p[1],p[2]),vector(-angles[1],-angles[0],angles[2]),hidden,cubes);
        }
        for (var anchor : anchors.entrySet()) {
            var p = anchor.getValue();
            boxes.bone(anchor.getKey(),null,vector(p[0],-p[1],p[2]),vector(0,0,0),false,List.of());
        }
        var first=layers.stream().filter(Objects::nonNull).findFirst()
                .orElseThrow(()->unsupported(request,"Inherited image size required"));
        layers.replaceAll(layer->layer==null?first:layer);
        var result = new CpmGeometry(quota);
        boxes.append(result,first.width(),first.height(),first.texture());
        return LegacyLayers.split(result.finish(request.source().identity(),formatId(),root),layers,quota);
    }

    private static double[] anchor(String name, JsonObject root) throws IOException {
        String base = name.endsWith("_overlay") ? name.substring(0,name.length()-8) : name;
        double[] point = switch (base) {
            case "head","body" -> new double[3];
            case "left_arm" -> new double[]{-5,-2,0};
            case "right_arm" -> new double[]{5,-2,name.equals("right_arm_overlay")?10:0};
            case "left_leg" -> new double[]{-1.9,-12,0};
            case "right_leg" -> new double[]{1.9,-12,0};
            default -> throw new IOException("Unknown Legacy parent "+name);
        };
        if (root.get("skeleton") instanceof JsonObject overrides) {
            if (overrides.containsKey(name)) return vector(overrides.get(name),3);
            if (overrides.containsKey(base+"_all")) return vector(overrides.get(base+"_all"),3);
        }
        return point;
    }

    private static ModelImportException unsupported(ImportRequest request, String feature) {
        return CpmPackage.failure(request.source().entry(),ImportErrorCode.UNSUPPORTED_FEATURE,feature,null);
    }
}
