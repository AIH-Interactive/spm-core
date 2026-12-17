package dev.spm.core.render.cpu;

import dev.spm.core.api.BoneMatrices;
import dev.spm.core.api.VertexBatch;

/** Scalar rigid vertex transformation; output is independent of Minecraft. */
public final class JavaCpuRenderer {
    private JavaCpuRenderer() {}
    /** Compacts visible vertices in source order and applies each bone's own glow. */
    public static VertexBatch transform(VertexBatch batch, BoneMatrices matrices) {
        int[] sourceBones=batch.boneIndices();
        boolean[] visible=matrices.visible();
        int count=0;
        for (int bone : sourceBones) {
            if (bone >= matrices.boneCount()) throw new IllegalArgumentException("Vertex bone index out of range");
            if (visible[bone]) count++;
        }
        float[] positions=new float[Math.multiplyExact(count,3)], normals=new float[positions.length];
        int[] bones=new int[count], glow=new int[count], boneGlow=matrices.glow();
        int[] colors=new int[count],boneColors=matrices.colorsRgba(),vertexColors=batch.colorsRgba();
        float[] sourcePositions=batch.positions(), sourceNormals=batch.normals();
        int output=0;
        int lastBone = -1;
        float m0 = 0, m1 = 0, m2 = 0, m4 = 0, m5 = 0, m6 = 0, m8 = 0, m9 = 0, m10 = 0, m12 = 0, m13 = 0, m14 = 0;
        float n0 = 0, n1 = 0, n2 = 0, n3 = 0, n4 = 0, n5 = 0, n6 = 0, n7 = 0, n8 = 0;
        int boneGlowCached = 0, boneColorCached = 0;
        for (int input=0;input<sourceBones.length;input++) {
            int bone=sourceBones[input];
            if (!visible[bone]) continue;
            if (bone != lastBone) {
                lastBone = bone;
                m0 = matrices.matrix(bone, 0); m1 = matrices.matrix(bone, 1); m2 = matrices.matrix(bone, 2);
                m4 = matrices.matrix(bone, 4); m5 = matrices.matrix(bone, 5); m6 = matrices.matrix(bone, 6);
                m8 = matrices.matrix(bone, 8); m9 = matrices.matrix(bone, 9); m10 = matrices.matrix(bone, 10);
                m12 = matrices.matrix(bone, 12); m13 = matrices.matrix(bone, 13); m14 = matrices.matrix(bone, 14);
                n0 = matrices.normal(bone, 0); n1 = matrices.normal(bone, 1); n2 = matrices.normal(bone, 2);
                n3 = matrices.normal(bone, 3); n4 = matrices.normal(bone, 4); n5 = matrices.normal(bone, 5);
                n6 = matrices.normal(bone, 6); n7 = matrices.normal(bone, 7); n8 = matrices.normal(bone, 8);
                boneGlowCached = boneGlow[bone];
                boneColorCached = boneColors[bone];
            }
            int src=input*3, dst=output*3;
            double spx = sourcePositions[src], spy = sourcePositions[src+1], spz = sourcePositions[src+2];
            double snx = sourceNormals[src], sny = sourceNormals[src+1], snz = sourceNormals[src+2];
            positions[dst]   = finite(m12 + (double)m0*spx + (double)m4*spy + (double)m8*spz);
            positions[dst+1] = finite(m13 + (double)m1*spx + (double)m5*spy + (double)m9*spz);
            positions[dst+2] = finite(m14 + (double)m2*spx + (double)m6*spy + (double)m10*spz);
            double d0 = (double)n0*snx + (double)n3*sny + (double)n6*snz;
            double d1 = (double)n1*snx + (double)n4*sny + (double)n7*snz;
            double d2 = (double)n2*snx + (double)n5*sny + (double)n8*snz;
            double length=Math.hypot(Math.hypot(d0,d1),d2);
            if (!Double.isFinite(length)) throw new IllegalArgumentException("Unrepresentable normal");
            if (length != 0) {
                normals[dst]   = finite(d0/length);
                normals[dst+1] = finite(d1/length);
                normals[dst+2] = finite(d2/length);
            }
            bones[output]=bone; glow[output]=boneGlowCached;colors[output]=tint(vertexColors[input],boneColorCached); output++;
        }
        return new VertexBatch(positions,normals,bones,glow,colors);
    }
    /** Logical normalized RGBA multiplication, rounded to the nearest 8-bit channel. */
    private static int tint(int vertex,int bone){
        if(vertex==0xffffffff)return bone;if(bone==0xffffffff)return vertex;
        int color=0;for(int shift=0;shift<32;shift+=8){int value=(((vertex>>>shift)&255)*((bone>>>shift)&255)+127)/255;color|=value<<shift;}return color;
    }

    private static float finite(double value) {
        float result=(float)value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("Unrepresentable transformed vertex");
        return result;
    }
}
