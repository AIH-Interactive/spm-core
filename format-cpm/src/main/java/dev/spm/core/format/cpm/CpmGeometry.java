package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.bedrock.BedrockJsonImporter;
import dev.spm.core.format.common.BoundedJson;
import java.io.IOException;
import java.util.*;

/** Part order is also material order. All indices in the returned document are global. */
final class CpmGeometry {
    private final BoundedJson.Quota quota;
    private final List<ModelDocument> parts = new ArrayList<>();
    private final List<Material> materials = new ArrayList<>();
    private int bones;
    private record Link(String parent,boolean implied) {}
    private final Map<Integer,Link> pending=new LinkedHashMap<>();
    private final Map<String,Integer> authored=new HashMap<>();

    CpmGeometry(BoundedJson.Quota quota) { this.quota = quota; }

    void addFile(JsonObject file, ResourceKey texture,boolean twoSided) throws IOException {
        if (!(file.get("format_version") instanceof JsonString version))
            throw new IOException("Missing geometry format_version");
        if (file.get("minecraft:geometry") instanceof JsonArray geometries) {
            if (geometries.values().isEmpty()) throw new IOException("Empty geometry list");
            for (var geometry : geometries.values()) {
                if (!(geometry instanceof JsonObject obj)) throw new IOException("Invalid geometry");
                addRemake(obj,version.value().equals("1.16.5") ? "1.16.0" : version.value(),texture,twoSided);
            }
        } else {
            int before = parts.size();
            for (var pair : file.values().entrySet()) {
                if (!pair.getKey().startsWith("geometry.")) continue;
                if (!(pair.getValue() instanceof JsonObject old)) throw new IOException("Invalid legacy geometry");
                var description = new JsonObject(Map.of("identifier",new JsonString(pair.getKey()),
                        "texture_width",dimension(old,"texturewidth"),"texture_height",dimension(old,"textureheight")));
                addRemake(old.with("description",description),version.value(),texture,twoSided);
            }
            if (parts.size() == before) throw new IOException("Missing geometry");
        }
    }

    private void addRemake(JsonObject model,String version,ResourceKey texture,boolean twoSided) throws IOException {
        var raw=StaticBoxes.list(model,"bones");
        var local=new HashSet<String>();
        quota.charge(384L*raw.size());
        for (var value:raw) {
            if (!(StaticBoxes.object(value).get("name") instanceof JsonString name))
                throw new IOException("Missing bone name");
            local.add(name.value());
        }
        var normalized=new ArrayList<JsonValue>();
        for (var value:raw) {
            quota.cancellation.check();
            var bone=StaticBoxes.object(value);
            String name=((JsonString)bone.get("name")).value();
            int id=bones+normalized.size();
            authored.merge(name,id,(a,b)->-1);
            if (bone.containsKey("parent") && !(bone.get("parent") instanceof JsonString))
                throw new IOException("Invalid parent");
            String parent=bone.get("parent") instanceof JsonString s?s.value():"";
            boolean implied=parent.isEmpty() || parent.equals("none");
            if (implied) parent=name.endsWith("_c")?name.substring(0,name.length()-2):"";
            if (!parent.isEmpty() && local.contains(parent)) {
                if (implied) bone=bone.with("parent",new JsonString(parent));
            } else {
                if (!parent.isEmpty()) pending.put(id,new Link(parent,implied));
                if (bone.containsKey("parent")) {
                    var fields=new LinkedHashMap<>(bone.values());
                    fields.remove("parent");
                    bone=new JsonObject(fields);
                }
            }
            normalized.add(CpmSurfaces.convert(bone,twoSided,quota));
        }
        addGeometry(model.with("bones",new JsonArray(normalized)),version,texture);
    }

    private static JsonNumber dimension(JsonObject obj, String field) throws IOException {
        if (obj.get(field) instanceof JsonNumber n) return n;
        throw new IOException("Missing " + field);
    }

    void addGeometry(JsonObject geometry, String version, ResourceKey texture) throws IOException {
        quota.charge(1024);
        var root = new JsonObject(Map.of("format_version",new JsonString(version),
                "minecraft:geometry",new JsonArray(List.of(geometry))));
        var doc = BedrockJsonImporter.project(root,null,quota);
        var material = doc.materials().get(0);
        materials.add(new Material("part-"+parts.size(),material.textureWidth(),material.textureHeight(),
                texture == null ? List.of() : List.of(texture)));
        parts.add(doc);
        bones = Math.addExact(bones,doc.skeleton().boneCount());
    }

    ModelDocument finish(String identity, String format, JsonObject metadata) throws IOException {
        var anchors=new LinkedHashMap<String,double[]>();
        for (Link link:pending.values()) {
            if (authored.containsKey(link.parent)) continue;
            double[] pivot=RemakeAnchors.pivot(metadata,link.parent);
            if (pivot!=null) {
                authored.put(link.parent,bones++);
                anchors.put(link.parent,pivot);
            }
        }
        quota.charge(512L*bones);
        var names = new ArrayList<String>(bones);
        var meshes = new ArrayList<Mesh>();
        var locators = new ArrayList<Locator>();
        int[] parents = new int[bones], glow = new int[bones];
        int size = Math.multiplyExact(bones,3);
        float[] pivots = new float[size], rotation = new float[size], translation = new float[size], scale = new float[size];
        boolean[] hidden = new boolean[bones], children = new boolean[bones];
        int base = 0;
        for (int part = 0; part < parts.size(); part++) {
            quota.cancellation.check();
            var doc = parts.get(part);
            var rig = doc.skeleton();
            var pose = doc.bindPose();
            String prefix = parts.size() == 1 ? "" : part + "/";
            int count = rig.boneCount();
            for (int i=0; i<count; i++) {
                names.add(prefix + rig.names().get(i));
                parents[base+i] = rig.parent(i)<0 ? -1 : base+rig.parent(i);
            }
            System.arraycopy(rig.pivots(),0,pivots,base*3,count*3);
            System.arraycopy(pose.rotations(),0,rotation,base*3,count*3);
            System.arraycopy(pose.translations(),0,translation,base*3,count*3);
            System.arraycopy(pose.scales(),0,scale,base*3,count*3);
            System.arraycopy(pose.ownHidden(),0,hidden,base,count);
            System.arraycopy(pose.childrenHidden(),0,children,base,count);
            System.arraycopy(pose.glow(),0,glow,base,count);
            for (var l : doc.locators())
                locators.add(new Locator(prefix+l.name(),base+l.boneIndex(),l.offset(),l.rotation(),l.ignoreInheritedScale()));
            for (var mesh : doc.meshes()) {
                var v = mesh.vertices();
                quota.charge(160L*v.vertexCount()+8L*mesh.indexCount()+96L*mesh.faces().size());
                int[] joints = v.boneIndices();
                for (int i=0;i<joints.length;i++) joints[i]+=base;
                var batch = new VertexBatch(v.positions(),v.normals(),joints,v.glow(),v.colorsRgba());
                var faces = new ArrayList<Face>();
                for (var face : mesh.faces())
                    faces.add(new Face(base+face.boneIndex(),face.cubeIndex(),face.firstVertex(),
                            face.direction(),face.mirrored()));
                meshes.add(new Mesh(prefix+mesh.name(),batch,mesh.uvs(),mesh.indices(),faces,mesh.bounds(),part));
            }
            base += count;
        }
        for (var anchor:anchors.entrySet()) {
            int index=names.size();
            names.add(anchor.getKey());
            parents[index]=-1;
            glow[index]=255;
            for (int j=0;j<3;j++) {
                pivots[3*index+j]=(float)(anchor.getValue()[j]/16);
                scale[3*index+j]=1;
            }
        }
        for (var entry:pending.entrySet()) {
            Link link=entry.getValue();
            Integer target=authored.get(link.parent);
            if (target==null && link.implied) continue;
            if (target==null || target<0) throw new IOException("Missing or ambiguous CPM parent "+link.parent);
            parents[entry.getKey()]=target;
        }
        return new ModelDocument(identity,format,new Skeleton(names,parents,pivots),meshes,
                new BonePose(rotation,translation,scale,hidden,children,glow),materials,locators,metadata);
    }
}
