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
                || probe.hasKey("parts")) return false;
        if (probe.hasKey("modelId") && probe instanceof JsonKeys json && isDefault(json.document())) return true;
        if (!probe.hasKey("bones")) return CpmPackage.relaxedProbe(request,bytes,"bones");
        if (probe.hasKey("modelId") || probe.hasKey("tickVars") || probe.hasKey("fpList")) return true;
        if (!(probe instanceof JsonKeys keys)) return false;
        return keys.document().get("bones") instanceof JsonArray bones && !bones.values().isEmpty()
                && bones.values().get(0) instanceof JsonObject first && first.containsKey("id")
                && (first.containsKey("boxes") || first.containsKey("quads"));
    }

    static boolean isDefault(JsonObject root) {
        return root!=null && !root.containsKey("bones") && !root.containsKey("parts")
                && root.get("modelId") instanceof JsonString id && id.value().equals("default")
                && root.get("modelName") instanceof JsonString;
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
        return "Static Legacy bind pose. Sample LegacySession for dynamic channels and apply host equipment separately.";
    }

    @Override ModelDocument decode(ImportRequest request, CpmPackage pack, BoundedJson.Quota quota,
                                   ImportTransaction tx) throws IOException {
        var root = pack.read(request.source().entry());
        if (root.containsKey("parts")) throw new IOException("Mixed Legacy and Remake definitions");
        if (isDefault(root)) {
            // The host draws its ordinary player. There is no custom mesh to fabricate.
            return new ModelDocument(request.source().identity(),formatId(),new Skeleton(List.of(),new int[0],new float[0]),
                    List.of(),BonePose.identity(0),List.of(),List.of(),root.with("bones",new JsonArray(List.of())));
        }
        var boxes = new StaticBoxes(quota);
        var layers=new ArrayList<LegacyLayers.Layer>();
        var images=new HashMap<ResourceKey,double[]>();
        var counts=new HashMap<String,Integer>();
        var inherited=new HashMap<String,LegacyLayers.Layer>();
        var origins = new HashMap<String,double[]>();
        var scaleParents=new ArrayList<String>();
        var scalePivots=new ArrayList<double[]>();
        var scaleValues=new ArrayList<double[]>();
        var anchors = new LinkedHashMap<String,double[]>();
        double[] dimensions = root.containsKey("textureSize") ? vector(root.get("textureSize"),2) : null;
        ResourceKey texture = root.get("texture") instanceof JsonString t ? texture(pack,root,t.value()) : null;
        for (var raw : list(root,"bones")) {
            quota.cancellation.check();
            var bone = object(raw);
            if (!(bone.get("id") instanceof JsonString id) || id.value().isBlank())
                throw new IOException("Missing Legacy bone ID");
            String parent = null;
            double[] p = bindVector(bone,"position",0);
            double[] parentPivot=new double[3];
            if (bone.containsKey("parent")) {
                if (!(bone.get("parent") instanceof JsonString ref)) throw new IOException("Invalid parent");
                if (!ref.value().equals("none")) {
                    parent = ref.value();
                    double[] base = origins.get(parent);
                    if (base==null) {
                        base = anchor(parent,root);
                        anchors.putIfAbsent(parent,base);
                    }
                    parentPivot=base;
                    for (int i=0;i<3;i++) p[i]+=base[i];
                }
            }
            int occurrence=counts.merge(id.value(),1,Integer::sum);
            String resolved=occurrence==1 && !anchors.containsKey(id.value())?id.value():id.value()+"#"+occurrence;
            if (origins.putIfAbsent(resolved,p)!=null) throw new IOException("Conflicting Legacy bone ID");
            String selector=bone.get("texture") instanceof JsonString image?image.value():null;
            var local=selector==null?texture:texture(pack,root,selector);
            var inheritedLayer=inherited.get(parent);
            if (selector==null && inheritedLayer!=null) {
                local=inheritedLayer.texture();
                selector=inheritedLayer.selector();
            }
            var grid=bone.containsKey("textureSize")?vector(bone.get("textureSize"),2):dimensions;
            if (!bone.containsKey("textureSize") && !bone.containsKey("texture") && inheritedLayer!=null)
                grid=new double[]{inheritedLayer.width(),inheritedLayer.height()};
            if (grid==null && local==null) grid=new double[]{64,64};
            if (grid==null && local!=null) {
                grid=images.get(local);
                if (grid==null) {grid=pack.imageSize(local);images.put(local,grid);}
            }
            var layer=new LegacyLayers.Layer(local,grid[0],grid[1],selector);
            inherited.put(resolved,layer);
            layers.add(layer);
            double[] angles = bindVector(bone,"rotation",0);
            var cubes = new ArrayList<JsonValue>();
            for (var value : list(bone,"boxes")) {
                var box = object(value);
                var c = vector(box.get("coordinates"),6);
                var uv = box.containsKey("textureOffset")?vector(box.get("textureOffset"),2):new double[2];
                cubes.add(boxes.box(vector(-p[0]-c[0]-c[3],p[1]+c[1],p[2]+c[2]-c[5]),
                        new double[]{c[3],c[4],c[5]},vector(uv),
                        box.containsKey("sizeAdd") ? number(box.get("sizeAdd")) : 0,box.get("mirror") instanceof JsonString m?Boolean.parseBoolean(m.value()):flag(box,"mirror",false)));
            }
            for (var value : list(bone,"quads")) {
                var quad=object(value);
                var c=vector(quad.get("coordinates"),5);
                var uv=quad.containsKey("textureOffset")?vector(quad.get("textureOffset"),2):new double[2];
                if (c[3]<0 || c[4]<0) throw new IOException("Negative quad size");
                double extra=quad.containsKey("sizeAdd") ? number(quad.get("sizeAdd")) : 0;
                quota.charge(2048);
                var face=new JsonObject(Map.of("uv",vector(uv),"uv_size",vector(c[3],c[4])));
                cubes.add(new JsonObject(Map.of(
                        "origin",vector(-p[0]-c[0]-c[3]-extra,p[1]+c[1]-extra,p[2]+c[2]),
                        "size",vector(c[3]+2*extra,c[4]+2*extra,0),
                        "uv",new JsonObject(Map.of("south",face)))));
            }
            boolean hidden=bone.get("visible") instanceof JsonBoolean visible && !visible.value();
            if (bone.containsKey("scale")) {
                scaleParents.add(parent);
                scalePivots.add(parentPivot);
                scaleValues.add(bindVector(bone,"scale",1));
                parent=LegacyTransform.SCALE+(scaleParents.size()-1);
            }
            boxes.bone(resolved,parent,vector(-p[0],p[1],p[2]),vector(angles[1],angles[0],angles[2]),hidden,cubes);
        }
        for (var anchor : anchors.entrySet()) {
            var p = anchor.getValue();
            boxes.bone(anchor.getKey(),null,vector(-p[0],p[1],p[2]),vector(0,0,0),false,List.of());
        }
        for(int i=0;i<scaleParents.size();i++) {
            double[] p=scalePivots.get(i);
            boxes.bone(LegacyTransform.SCALE+i,scaleParents.get(i),vector(-p[0],p[1],p[2]),vector(0,0,0),false,List.of());
        }
        if (layers.isEmpty()) throw unsupported(request,"Missing Legacy bones");
        var first=layers.get(0);
        var result = new CpmGeometry(quota);
        boxes.append(result,first.width(),first.height(),first.texture());
        var doc=LegacyLayers.split(result.finish(request.source().identity(),formatId(),root),layers,quota);
        var pose=doc.bindPose();
        var angles=pose.rotations();
        var translations=pose.translations();
        var scales=pose.scales();
        for (int i=0;i<layers.size();i++) LegacyTransform.rotate(doc.skeleton(),i,angles,translations);
        for(int i=0;i<scaleValues.size();i++) for(int j=0;j<3;j++)
            scales[3*(layers.size()+anchors.size()+i)+j]=(float)scaleValues.get(i)[j];
        return new ModelDocument(doc.identity(),doc.sourceFormat(),doc.skeleton(),doc.meshes(),
                new BonePose(angles,translations,scales,pose.ownHidden(),pose.childrenHidden(),pose.glow(),pose.colorsRgba()),
                doc.materials(),doc.locators(),doc.metadata());
    }

    private static ResourceKey texture(CpmPackage pack,JsonObject root,String value) throws IOException {
        if (value.startsWith("var.") && root.get("variables") instanceof JsonObject vars
                && vars.get(value.substring(4)) instanceof JsonString expression) value=expression.value();
        if (value.startsWith("if("))
            value=LegacyTexture.select(root,value,key->key.equals("health")?20:key.startsWith("item.")?-1:0);
        if (value.equals("tex.skin")) return null;
        if (value.startsWith("tex.")) return pack.sibling(value.substring(4)+".png");
        return pack.sibling(value);
    }

    private static double[] anchor(String name, JsonObject root) throws IOException {
        String base = name.endsWith("_overlay") ? name.substring(0,name.length()-8) : name;
        double[] point = switch (base) {
            case "head","body" -> new double[]{0,24,0};
            case "left_arm" -> new double[]{-5,22,0};
            case "right_arm" -> new double[]{5,22,0};
            case "left_leg" -> new double[]{-1.9,12,0};
            case "right_leg" -> new double[]{1.9,12,0};
            default -> throw new IOException("Unknown Legacy parent "+name);
        };
        if (root.get("skeleton") instanceof JsonObject overrides) {
            String key=overrides.containsKey(name)?name:base+"_all";
            if (overrides.containsKey(key)) {
                point=bindVector(overrides,key,0);
                point[1]+=24;
            }
        }
        return point;
    }

    private static ModelImportException unsupported(ImportRequest request, String feature) {
        return CpmPackage.failure(request.source().entry(),ImportErrorCode.UNSUPPORTED_FEATURE,feature,null);
    }
}
