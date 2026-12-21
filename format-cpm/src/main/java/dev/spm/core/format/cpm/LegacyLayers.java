package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.IOException;
import java.util.*;

/** Partition rigid faces without duplicating the rig or re-parsing geometry for every texture. */
final class LegacyLayers {
    record Layer(ResourceKey texture,double width,double height,String selector) {}
    private LegacyLayers() {}

    static ModelDocument split(ModelDocument doc,List<Layer> layers,BoundedJson.Quota quota) throws IOException {
        Layer base=layers.get(0);
        if (layers.stream().allMatch(base::equals)) return doc;
        Mesh source=doc.meshes().get(0);
        quota.charge(192L*source.vertices().vertexCount()+512L*layers.size());
        var groups=new LinkedHashMap<Layer,List<Face>>();
        for (Face face:source.faces())
            groups.computeIfAbsent(layers.get(face.boneIndex()),k->new ArrayList<>()).add(face);
        var materials=new ArrayList<Material>();
        var meshes=new ArrayList<Mesh>();
        var positions=source.vertices().positions();
        var normals=source.vertices().normals();
        var coords=source.uvs();
        var indices=source.indices();
        for (var entry:groups.entrySet()) {
            Layer layer=entry.getKey();
            if (!(layer.width>0 && layer.height>0 && layer.width<=Integer.MAX_VALUE && layer.height<=Integer.MAX_VALUE
                    && layer.width==Math.rint(layer.width) && layer.height==Math.rint(layer.height)))
                throw new IOException("Invalid Legacy grid");
            int id=materials.size();
            materials.add(new Material("layer-"+id,(int)layer.width,(int)layer.height,
                    layer.texture==null?List.of():List.of(layer.texture)));
            int n=entry.getValue().size()*4;
            int[] joints=new int[n],triangles=new int[n/4*6];
            float[] p=new float[3*n],normal=new float[3*n],uv=new float[2*n];
            float[] min={Float.MAX_VALUE,Float.MAX_VALUE,Float.MAX_VALUE};
            float[] max={-Float.MAX_VALUE,-Float.MAX_VALUE,-Float.MAX_VALUE};
            var faces=new ArrayList<Face>();
            for (Face face:entry.getValue()) {
                quota.cancellation.check();
                int start=face.firstVertex(),out=faces.size()*4;
                faces.add(new Face(face.boneIndex(),face.cubeIndex(),out,face.direction(),face.mirrored()));
                System.arraycopy(positions,start*3,p,out*3,12);
                System.arraycopy(normals,start*3,normal,out*3,12);
                Arrays.fill(joints,out,out+4,face.boneIndex());
                for(int j=0;j<6;j++) triangles[out/4*6+j]=indices[start/4*6+j]-start+out;
                for(int j=0;j<4;j++) {
                    uv[(out+j)*2]=(float)(coords[(start+j)*2]*base.width/layer.width);
                    uv[(out+j)*2+1]=(float)(coords[(start+j)*2+1]*base.height/layer.height);
                    for(int a=0;a<3;a++) {
                        float value=p[(out+j)*3+a];
                        min[a]=Math.min(min[a],value);
                        max[a]=Math.max(max[a],value);
                    }
                }
            }
            meshes.add(new Mesh(source.name()+"/"+id,new VertexBatch(p,normal,joints),uv,triangles,faces,
                    new Bounds(min[0],min[1],min[2],max[0],max[1],max[2]),id));
        }
        return new ModelDocument(doc.identity(),doc.sourceFormat(),doc.skeleton(),meshes,doc.bindPose(),
                materials,doc.locators(),doc.metadata());
    }
}
