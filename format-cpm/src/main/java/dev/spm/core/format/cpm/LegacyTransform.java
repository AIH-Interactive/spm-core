package dev.spm.core.format.cpm;

import dev.spm.core.api.Skeleton;

/** Encode Legacy S*R*T in the ordinary Core rig. A scale parent supplies S in parent axes.
 * R*T(p) equals T(R*p)*R, with the baked pivot offset removed from the translation channel. */
final class LegacyTransform {
    static final String SCALE="$cpm.scale/";
    private LegacyTransform() {}

    static void rotate(Skeleton rig,int bone,float[] rotation,float[] translation) {
        int k=bone*3;
        if (rotation[k]==0 && rotation[k+1]==0 && rotation[k+2]==0) return;
        int parent=rig.parent(bone);
        double px=rig.pivot(bone,0)-(parent<0?0:rig.pivot(parent,0));
        double py=rig.pivot(bone,1)-(parent<0?0:rig.pivot(parent,1));
        double pz=rig.pivot(bone,2)-(parent<0?0:rig.pivot(parent,2));
        double x=translation[k]+px, y=translation[k+1]+py, z=translation[k+2]+pz;
        double sx=Math.sin(rotation[k]),cx=Math.cos(rotation[k]);
        double sy=Math.sin(rotation[k+1]),cy=Math.cos(rotation[k+1]);
        double sz=Math.sin(rotation[k+2]),cz=Math.cos(rotation[k+2]);
        double y1=y*cx-z*sx,z1=z*cx+y*sx;
        double x2=x*cy+z1*sy,z2=z1*cy-x*sy;
        translation[k]=(float)(x2*cz-y1*sz-px);
        translation[k+1]=(float)(x2*sz+y1*cz-py);
        translation[k+2]=(float)(z2-pz);
    }
}
