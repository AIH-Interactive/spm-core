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

    CpmGeometry(BoundedJson.Quota quota) { this.quota = quota; }

    void addFile(JsonObject file, ResourceKey texture) throws IOException {
        if (!(file.get("format_version") instanceof JsonString version))
            throw new IOException("Missing geometry format_version");
        if (file.get("minecraft:geometry") instanceof JsonArray geometries) {
            if (geometries.values().isEmpty()) throw new IOException("Empty geometry list");
            for (var geometry : geometries.values()) {
                if (!(geometry instanceof JsonObject obj)) throw new IOException("Invalid geometry");
                addGeometry(obj,version.value().equals("1.16.5") ? "1.16.0" : version.value(),texture);
            }
        } else {
            int before = parts.size();
            for (var pair : file.values().entrySet()) {
                if (!pair.getKey().startsWith("geometry.")) continue;
                if (!(pair.getValue() instanceof JsonObject old)) throw new IOException("Invalid legacy geometry");
                var description = new JsonObject(Map.of("identifier",new JsonString(pair.getKey()),
                        "texture_width",dimension(old,"texturewidth"),"texture_height",dimension(old,"textureheight")));
                addGeometry(old.with("description",description),version.value(),texture);
            }
            if (parts.size() == before) throw new IOException("Missing geometry");
        }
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
        return new ModelDocument(identity,format,new Skeleton(names,parents,pivots),meshes,
                new BonePose(rotation,translation,scale,hidden,children,glow),materials,locators,metadata);
    }
}
