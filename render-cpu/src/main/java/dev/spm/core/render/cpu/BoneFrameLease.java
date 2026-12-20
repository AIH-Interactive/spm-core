package dev.spm.core.render.cpu;

import java.nio.FloatBuffer;
import java.util.Objects;

/** Lease identity is the generation. A stale close cannot release a later frame. */
public final class BoneFrameLease implements BoneFrameView, AutoCloseable {
    private final BoneWorkspace work;

    BoneFrameLease(BoneWorkspace work) { this.work = work; }

    private void check() {
        if (work.active != this) throw new IllegalStateException("Expired frame");
    }

    @Override public void close() {
        synchronized (work) { if (work.active == this) work.active = null; }
    }

    public int boneCount() { synchronized (work) { check(); return work.visible.length; } }
    public boolean visible(int bone) { synchronized (work) { check(); return work.visible[bone]; } }
    public boolean descendantVisible(int bone) { synchronized (work) { check(); return work.descendants[bone]; } }
    public int glow(int bone) { synchronized (work) { check(); return work.glow[bone]; } }
    public int colorRgba(int bone) { synchronized (work) { check(); return work.colors[bone]; } }

    public void copyTransformsTo(int first, int count, FloatBuffer target) {
        copy(work.matrices, 16, first, count, target);
    }

    public void copyNormalsTo(int first, int count, FloatBuffer target) {
        copy(work.normals, 9, first, count, target);
    }

    public void copyLocatorsTo(int first, int count, FloatBuffer target) {
        copy(work.locators, 3, first, count, target);
    }

    private void copy(float[] data, int stride, int first, int count, FloatBuffer target) {
        synchronized (work) {
            check();
            Objects.checkFromIndexSize(first, count, work.visible.length);
            target.put(data, first * stride, count * stride);
        }
    }
}
