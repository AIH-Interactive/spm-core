package dev.spm.core.render.cpu;

import java.nio.FloatBuffer;

/** Column-major matrices. Ranges use bone indices, target positions use floats. */
public interface BoneFrameView {
    int boneCount();
    boolean visible(int bone);
    boolean descendantVisible(int bone);
    int glow(int bone);
    int colorRgba(int bone);
    void copyTransformsTo(int first, int count, FloatBuffer target);
    void copyNormalsTo(int first, int count, FloatBuffer target);
    void copyLocatorsTo(int first, int count, FloatBuffer target);
    default void copyTransformsTo(FloatBuffer target) { copyTransformsTo(0, boneCount(), target); }
    default void copyNormalsTo(FloatBuffer target) { copyNormalsTo(0, boneCount(), target); }
}
