package dev.spm.core.scene;

/** Final-local ZYX rotation interpolation. Initial rotation has already been included in both inputs. */
final class PoseRotation {
    /**
     * Half-width of the gimbal band measured on {@code cos(pitch)}. Inside the band the ZYX
     * decomposition collapses its one remaining degree of freedom ({@code atan2(0,0)} is 0), so the
     * roll/yaw split has to come from {@code start} instead of from the decomposition.
     */
    private static final double GIMBAL_COS=1e-7;

    private PoseRotation() { }
    static void axes(float[] start,float[] end,int offset,double alpha,boolean shortest,float[] result) {
        for (int axis=0;axis<3;axis++) {
            int index=offset+axis; double delta=(double)end[index]-start[index];
            if (shortest) delta-=Math.floor((delta+Math.PI)/(2*Math.PI))*2*Math.PI;
            result[index]=PoseAnimationLibrary.representable(start[index]+delta*alpha);
        }
    }
    static void blend(float[] start,float[] end,int offset,double alpha,float[] result) {
        if (alpha<=0) { System.arraycopy(start,offset,result,offset,3); return; }
        if (alpha>=1) { System.arraycopy(end,offset,result,offset,3); return; }
        // `result` may alias either input (CodedPlayback.blendInPlace and both CodedPoseMixer call
        // sites pass an input as the destination), so the reference components are read first.
        double startX=start[offset],startY=start[offset+1],startZ=start[offset+2];
        double[] a=quaternion(start,offset),b=quaternion(end,offset);
        double dot=0;
        for (int i=0;i<4;i++) dot+=a[i]*b[i];
        double sign=dot<0?-1:1,norm=0;
        double[] q=new double[4];
        for (int i=0;i<4;i++) { q[i]=a[i]*(1-alpha)+b[i]*alpha*sign; norm+=q[i]*q[i]; }
        norm=Math.sqrt(norm);
        for (int i=0;i<4;i++) q[i]/=norm;
        double x=q[0],y=q[1],z=q[2],w=q[3];
        double sinPitch=2*(w*y-x*z);
        double ex,ey,ez;
        if (Math.sqrt(Math.max(0,1-sinPitch*sinPitch))<GIMBAL_COS) {
            // pitch is +-PI/2: roll and yaw turn about the same axis and only yaw-roll (at +PI/2)
            // or yaw+roll (at -PI/2) survives. atan2(0,0) reports 0 for both, which drops that
            // axis of rotation entirely, so recover the invariant from the quaternion and split it
            // with the roll the blend started from.
            ey=sinPitch>0?Math.PI/2:-Math.PI/2;
            double invariant=2*Math.atan2(z,w);
            ex=startX;
            ez=sinPitch>0?invariant+ex:invariant-ex;
        } else {
            ex=Math.atan2(2*(y*z+w*x),1-2*(x*x+y*y));
            ey=Math.asin(Math.max(-1,Math.min(1,sinPitch)));
            ez=Math.atan2(2*(x*y+w*z),1-2*(y*y+z*z));
            // (x, y, z) and (x+PI, PI-y, z+PI) are the same rotation:
            // Rz(z+PI)Ry(PI-y)Rx(x+PI) = Rz(z)[Rz(PI)Ry(PI-y)Rx(PI)]Rx(x), Rz(PI)Ry(PI-y)=Rx(PI)Ry(-y)
            // and Rx(PI)Ry(-y)Rx(PI)=Ry(y), so the bracket collapses to Ry(y). The mixer adds Euler
            // components linearly (bind + delta), where the two triples are not interchangeable, so
            // keep the one closest to `start`: that is the branch the fade actually leaves from.
            double altX=ex+Math.PI,altY=Math.PI-ey,altZ=ez+Math.PI;
            if (branchDistance(altX,altY,altZ,startX,startY,startZ)<branchDistance(ex,ey,ez,startX,startY,startZ)) {
                ex=altX;ey=altY;ez=altZ;
            }
        }
        result[offset]=PoseAnimationLibrary.representable(nearestRepresentative(ex,startX));
        result[offset+1]=PoseAnimationLibrary.representable(nearestRepresentative(ey,startY));
        result[offset+2]=PoseAnimationLibrary.representable(nearestRepresentative(ez,startZ));
    }
    /** Squared component distance to a reference triple, measured on the nearest 2*PI representative. */
    private static double branchDistance(double x,double y,double z,double rx,double ry,double rz) {
        double dx=nearestRepresentative(x,rx)-rx,dy=nearestRepresentative(y,ry)-ry,dz=nearestRepresentative(z,rz)-rz;
        return dx*dx+dy*dy+dz*dz;
    }
    /**
     * Wraps {@code angle} into [-PI,PI], then to the 2*PI-shifted representative nearest {@code reference}.
     * A 2*PI shift of one Euler angle leaves the rotation unchanged, so this only picks the components a
     * linearly added blend can follow: a path whose roll passes through +-PI (for example
     * {@code (3,2,-3) -> (-3,2.5,3)}) has no continuous representative inside [-PI,PI], and the
     * components next to {@code start} are the ones the transition leaves from.
     */
    private static double nearestRepresentative(double angle,double reference) {
        double wrapped=angle%(2*Math.PI);
        if (wrapped>Math.PI) wrapped-=2*Math.PI; else if (wrapped<-Math.PI) wrapped+=2*Math.PI;
        return wrapped+2*Math.PI*Math.rint((reference-wrapped)/(2*Math.PI));
    }
    private static double[] quaternion(float[] euler,int offset) {
        double x=euler[offset]/2.0,y=euler[offset+1]/2.0,z=euler[offset+2]/2.0;
        double cx=Math.cos(x),sx=Math.sin(x),cy=Math.cos(y),sy=Math.sin(y),cz=Math.cos(z),sz=Math.sin(z);
        return new double[]{cz*cy*sx-sz*sy*cx,cz*sy*cx+sz*cy*sx,sz*cy*cx-cz*sy*sx,cz*cy*cx+sz*sy*sx};
    }
}
