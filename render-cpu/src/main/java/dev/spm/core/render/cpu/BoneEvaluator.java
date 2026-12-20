package dev.spm.core.render.cpu;

import dev.spm.core.api.BoneMatrices;
import dev.spm.core.api.BonePose;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.api.Skeleton;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Scalar bone extraction in normalized Core coordinates. */
public final class BoneEvaluator {
    /**
     * Working credits charged per evaluated bone before allocation: 16 matrix floats, 9 normal
     * floats, 3 locator floats, plus the visibility and selection flags and the per-bone temporaries.
     * It is a modelled upper bound, deliberately larger than the exact array sizes, so a budget
     * rejection happens before any large allocation rather than after it.
     */
    public static final long WORKING_BYTES_PER_BONE = 256;
    private BoneEvaluator() {}
    public static BoneMatrices evaluate(Skeleton skeleton, BonePose pose) {
        return evaluate(skeleton, pose, identity());
    }

    /** rootPose is an explicit nonsingular affine column-major transform. */
    public static BoneMatrices evaluate(Skeleton skeleton, BonePose pose, float[] rootPose) {
        return extract(skeleton, pose, rootPose, -1);
    }

    /**
     * Budgeted evaluation: reserves the modelled working credits up front, so an oversized request
     * fails with {@link dev.spm.core.api.ResourceBudgetExceededException} before allocating, and
     * releases them on every path including failure. Callers that already reserve a larger frame
     * working set (for example {@code ModelFrameRenderer}) should keep using the unbudgeted overload
     * to avoid double charging.
     */
    public static BoneMatrices evaluate(Skeleton skeleton, BonePose pose, float[] rootPose,
                                        ResourceBudget budget, CancellationToken token) {
        Objects.requireNonNull(budget);
        Objects.requireNonNull(token);
        token.check();
        long working = Math.multiplyExact((long) Objects.requireNonNull(skeleton).boneCount(),
                WORKING_BYTES_PER_BONE);
        var reservation = budget.reserve(working);
        try {
            token.check();
            BoneMatrices result = extract(skeleton, pose, rootPose, -1);
            token.check();
            return result;
        } finally {
            reservation.close();
        }
    }

    /** Extract one local subtree, ignoring all transforms and hiding above root. */
    public static BoneMatrices evaluateSubtree(Skeleton skeleton, BonePose pose, int root) {
        Objects.checkIndex(root, skeleton.boneCount());
        return extract(skeleton, pose, identity(), root);
    }

    private static BoneMatrices extract(Skeleton skeleton, BonePose pose, float[] rootPose, int root) {
        BoneWorkspace work = new BoneWorkspace(skeleton.boneCount());
        fill(skeleton, pose, rootPose, root, work, null);
        return new BoneMatrices(work.matrices, work.normals, work.visible, work.descendants,
                work.locators, work.glow, work.colors);
    }

    public static BoneFrameLease evaluateInto(Skeleton skeleton, BonePose pose, float[] rootPose,
                                               BoneWorkspace work, CancellationToken token) {
        return evaluateInto(skeleton, pose, rootPose, -1, work, token);
    }

    /** Use -1 for the entire skeleton or a local subtree root. */
    public static BoneFrameLease evaluateInto(Skeleton skeleton, BonePose pose, float[] rootPose,
                                               int root, BoneWorkspace work, CancellationToken token) {
        if (root != -1) Objects.checkIndex(root, skeleton.boneCount());
        synchronized (work) {
            work.requireFree(skeleton.boneCount());
            token.check();
            fill(skeleton, pose, rootPose, root, work, token);
            token.check();
            return work.active = new BoneFrameLease(work);
        }
    }

    private static void fill(Skeleton skeleton, BonePose pose, float[] rootPose, int root,
                             BoneWorkspace work, CancellationToken token) {
        int n = skeleton.boneCount();
        if (pose.boneCount() != n) throw new IllegalArgumentException("Pose does not match skeleton");
        float[] outer = rootPose.clone();
        if (outer.length != 16) throw new IllegalArgumentException("Root matrix must have 16 elements");
        for (float value : outer) finite(value);
        if (outer[3] != 0 || outer[7] != 0 || outer[11] != 0 || outer[15] != 1)
            throw new IllegalArgumentException("Root matrix must be affine");
        validateNormal(outer); // Reject a singular or unrepresentable root before traversal.
        work.clear();
        float[] matrices = work.matrices, normals = work.normals, locators = work.locators;
        boolean[] visible = work.visible, descendants = work.descendants, selected = work.selected;
        for (int index = 0; index < n; index++) {
            if (token != null && (index & 255) == 0) token.check();
            int bone = skeleton.evaluationBoneAt(index);
            work.glow[bone] = pose.glowAt(bone);
            work.colors[bone] = pose.colorAt(bone);
            int parent = skeleton.parent(bone);
            selected[bone] = root == -1 || bone == root || parent >= 0 && selected[parent];
            if (!selected[bone]) continue;
            boolean localRoot = bone == root;
            if (!localRoot && parent >= 0 && !descendants[parent]) continue;
            int v = bone * 3;
            float sxScale = pose.scaleAt(bone, 0), syScale = pose.scaleAt(bone, 1), szScale = pose.scaleAt(bone, 2);
            if (sxScale == 0 || syScale == 0 || szScale == 0) continue;

            double rx = pose.rotationAt(bone, 0), ry = pose.rotationAt(bone, 1), rz = pose.rotationAt(bone, 2);
            float px = skeleton.pivot(bone, 0), py = skeleton.pivot(bone, 1), pz = skeleton.pivot(bone, 2);
            float[] parentBase = (localRoot || parent < 0) ? outer : matrices;
            int po = (localRoot || parent < 0) ? 0 : parent * 16;
            int dst = bone * 16;

            float p0 = parentBase[po],   p1 = parentBase[po+1],  p2 = parentBase[po+2],  p3 = parentBase[po+3];
            float p4 = parentBase[po+4], p5 = parentBase[po+5],  p6 = parentBase[po+6],  p7 = parentBase[po+7];
            float p8 = parentBase[po+8], p9 = parentBase[po+9],  p10 = parentBase[po+10], p11 = parentBase[po+11];
            float p12 = parentBase[po+12], p13 = parentBase[po+13], p14 = parentBase[po+14], p15 = parentBase[po+15];

            float w0, w1, w2, w3, w4, w5, w6, w7, w8, w9, w10, w11, w12, w13, w14, w15;
            if (rx == 0.0 && ry == 0.0 && rz == 0.0) {
                float l00 = finite(sxScale), l11 = finite(syScale), l22 = finite(szScale);
                float l30 = finite(((double) px + pose.translationAt(bone, 0))     - (double) l00 * px);
                float l31 = finite(((double) py + pose.translationAt(bone, 1)) - (double) l11 * py);
                float l32 = finite(((double) pz + pose.translationAt(bone, 2)) - (double) l22 * pz);

                w0  = finite((double)p0*l00); w1  = finite((double)p1*l00); w2  = finite((double)p2*l00); w3  = finite((double)p3*l00);
                w4  = finite((double)p4*l11); w5  = finite((double)p5*l11); w6  = finite((double)p6*l11); w7  = finite((double)p7*l11);
                w8  = finite((double)p8*l22); w9  = finite((double)p9*l22); w10 = finite((double)p10*l22); w11 = finite((double)p11*l22);
                w12 = finite((double)p0*l30 + (double)p4*l31 + (double)p8*l32  + p12);
                w13 = finite((double)p1*l30 + (double)p5*l31 + (double)p9*l32  + p13);
                w14 = finite((double)p2*l30 + (double)p6*l31 + (double)p10*l32 + p14);
                w15 = finite((double)p3*l30 + (double)p7*l31 + (double)p11*l32 + p15);
            } else {
                double cx = Math.cos(rx), sx = Math.sin(rx);
                double cy = Math.cos(ry), sy = Math.sin(ry);
                double cz = Math.cos(rz), sz = Math.sin(rz);

                float l00 = finite((cz * cy) * sxScale);
                float l01 = finite((sz * cy) * sxScale);
                float l02 = finite((-sy) * sxScale);
                float l10 = finite((cz * sy * sx - sz * cx) * syScale);
                float l11 = finite((sz * sy * sx + cz * cx) * syScale);
                float l12 = finite((cy * sx) * syScale);
                float l20 = finite((cz * sy * cx + sz * sx) * szScale);
                float l21 = finite((sz * sy * cx - cz * sx) * szScale);
                float l22 = finite((cy * cx) * szScale);

                float l30 = finite((((double) px + pose.translationAt(bone, 0))     - (double) l00 * px) - (double) l10 * py - (double) l20 * pz);
                float l31 = finite((((double) py + pose.translationAt(bone, 1)) - (double) l01 * px) - (double) l11 * py - (double) l21 * pz);
                float l32 = finite((((double) pz + pose.translationAt(bone, 2)) - (double) l02 * px) - (double) l12 * py - (double) l22 * pz);

                w0 = finite((double)p0*l00 + (double)p4*l01 + (double)p8*l02);
                w1 = finite((double)p1*l00 + (double)p5*l01 + (double)p9*l02);
                w2 = finite((double)p2*l00 + (double)p6*l01 + (double)p10*l02);
                w3 = finite((double)p3*l00 + (double)p7*l01 + (double)p11*l02);

                w4 = finite((double)p0*l10 + (double)p4*l11 + (double)p8*l12);
                w5 = finite((double)p1*l10 + (double)p5*l11 + (double)p9*l12);
                w6 = finite((double)p2*l10 + (double)p6*l11 + (double)p10*l12);
                w7 = finite((double)p3*l10 + (double)p7*l11 + (double)p11*l12);

                w8  = finite((double)p0*l20 + (double)p4*l21 + (double)p8*l22);
                w9  = finite((double)p1*l20 + (double)p5*l21 + (double)p9*l22);
                w10 = finite((double)p2*l20 + (double)p6*l21 + (double)p10*l22);
                w11 = finite((double)p3*l20 + (double)p7*l21 + (double)p11*l22);

                w12 = finite((double)p0*l30 + (double)p4*l31 + (double)p8*l32 + p12);
                w13 = finite((double)p1*l30 + (double)p5*l31 + (double)p9*l32 + p13);
                w14 = finite((double)p2*l30 + (double)p6*l31 + (double)p10*l32 + p14);
                w15 = finite((double)p3*l30 + (double)p7*l31 + (double)p11*l32 + p15);
            }

            matrices[dst]    = w0;  matrices[dst+1]  = w1;  matrices[dst+2]  = w2;  matrices[dst+3]  = w3;
            matrices[dst+4]  = w4;  matrices[dst+5]  = w5;  matrices[dst+6]  = w6;  matrices[dst+7]  = w7;
            matrices[dst+8]  = w8;  matrices[dst+9]  = w9;  matrices[dst+10] = w10; matrices[dst+11] = w11;
            matrices[dst+12] = w12; matrices[dst+13] = w13; matrices[dst+14] = w14; matrices[dst+15] = w15;

            writeNormal(w0, w4, w8, w1, w5, w9, w2, w6, w10, normals, bone * 9);
            visible[bone] = !pose.hiddenAt(bone);
            descendants[bone] = !pose.childrenHiddenAt(bone);
            // Anchor in the PARENT frame: the bone own animated translation is deliberately excluded,
            // matching YSM locator writer (translate(pivotX - animTx, pivotY + animTy, ...)). Reporting
            // pivot + ownPosition makes every follower loop that closes over its own bone_pivot_abs
            // unit-gain: the seeded offset never decays and the part parks far from the player.
            locators[v]     = finite((double)p12 + (double)p0*px + (double)p4*py + (double)p8*pz);
            locators[v + 1] = finite((double)p13 + (double)p1*px + (double)p5*py + (double)p9*pz);
            locators[v + 2] = finite((double)p14 + (double)p2*px + (double)p6*py + (double)p10*pz);
        }
    }

    private static void validateNormal(float[] matrix) {
        double a=matrix[0],b=matrix[4],c=matrix[8],d=matrix[1],e=matrix[5],f=matrix[9];
        double g=matrix[2],h=matrix[6],i=matrix[10];
        double determinant=a*(e*i-f*h)-b*(d*i-f*g)+c*(d*h-e*g);
        if (determinant == 0 || !Double.isFinite(determinant))
            throw new IllegalArgumentException("Singular normal transform");
        finite((e*i-f*h)/determinant); finite((c*h-b*i)/determinant); finite((b*f-c*e)/determinant);
        finite((f*g-d*i)/determinant); finite((a*i-c*g)/determinant); finite((c*d-a*f)/determinant);
        finite((d*h-e*g)/determinant); finite((b*g-a*h)/determinant); finite((a*e-b*d)/determinant);
    }

    private static void writeNormal(double a, double b, double c, double d, double e, double f,
                                    double g, double h, double i, float[] normals, int dst) {
        double determinant=a*(e*i-f*h)-b*(d*i-f*g)+c*(d*h-e*g);
        if (determinant == 0 || !Double.isFinite(determinant))
            throw new IllegalArgumentException("Singular normal transform");
        normals[dst]   = finite((e*i-f*h)/determinant);
        normals[dst+1] = finite((c*h-b*i)/determinant);
        normals[dst+2] = finite((b*f-c*e)/determinant);
        normals[dst+3] = finite((f*g-d*i)/determinant);
        normals[dst+4] = finite((a*i-c*g)/determinant);
        normals[dst+5] = finite((c*d-a*f)/determinant);
        normals[dst+6] = finite((d*h-e*g)/determinant);
        normals[dst+7] = finite((b*g-a*h)/determinant);
        normals[dst+8] = finite((a*e-b*d)/determinant);
    }

    private static float finite(double value) {
        float result=(float)value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("Unrepresentable matrix result");
        return result;
    }

    private static float[] identity() {
        return new float[] {1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1};
    }

    /** Evaluated attachment transform and world position of a {@link ModelDocument.Locator}. */
    public record LocatorPose(String name, int boneIndex, float[] transform, float[] position, boolean visible) {
        public LocatorPose {
            Objects.requireNonNull(name);
            transform = transform.clone();
            position = position.clone();
            if (transform.length != 16 || position.length != 3) {
                throw new IllegalArgumentException("Invalid locator pose sizes");
            }
        }
        @Override public float[] transform() { return transform.clone(); }
        @Override public float[] position() { return position.clone(); }
    }

    /** Evaluates each locator's 4x4 model-space transform against already-evaluated {@link BoneMatrices}. */
    public static List<LocatorPose> evaluateLocators(List<ModelDocument.Locator> locators, BoneMatrices matrices) {
        Objects.requireNonNull(locators);
        Objects.requireNonNull(matrices);
        int bones = matrices.boneCount();
        var result = new ArrayList<LocatorPose>(locators.size());
        for (ModelDocument.Locator locator : locators) {
            int bone = locator.boneIndex();
            Objects.checkIndex(bone, bones);
            boolean visible = matrices.visible()[bone];
            float[] boneTransform = new float[16];
            for (int i = 0; i < 16; i++) boneTransform[i] = matrices.matrix(bone, i);
            float[] offset = locator.offset();
            float[] rotation = locator.rotation();
            float[] local = localTransform(offset, rotation);
            float[] world = SkinMath.multiply(boneTransform, local);
            if (locator.ignoreInheritedScale() && visible) {
                for (int col = 0; col < 3; col++) {
                    double sx = world[col * 4], sy = world[col * 4 + 1], sz = world[col * 4 + 2];
                    double len = Math.hypot(Math.hypot(sx, sy), sz);
                    if (len > 0) {
                        world[col * 4] = finite(sx / len);
                        world[col * 4 + 1] = finite(sy / len);
                        world[col * 4 + 2] = finite(sz / len);
                    }
                }
            }
            float[] pos = {world[12], world[13], world[14]};
            result.add(new LocatorPose(locator.name(), bone, world, pos, visible));
        }
        return List.copyOf(result);
    }

    private static float[] localTransform(float[] offset, float[] rotationDegrees) {
        double rx = Math.toRadians(rotationDegrees[0]);
        double ry = Math.toRadians(rotationDegrees[1]);
        double rz = Math.toRadians(rotationDegrees[2]);
        double cx = Math.cos(rx), sx = Math.sin(rx);
        double cy = Math.cos(ry), sy = Math.sin(ry);
        double cz = Math.cos(rz), sz = Math.sin(rz);
        float[] m = identity();
        m[0] = finite(cz * cy);
        m[1] = finite(sz * cy);
        m[2] = finite(-sy);
        m[4] = finite(cz * sy * sx - sz * cx);
        m[5] = finite(sz * sy * sx + cz * cx);
        m[6] = finite(cy * sx);
        m[8] = finite(cz * sy * cx + sz * sx);
        m[9] = finite(sz * sy * cx - cz * sx);
        m[10] = finite(cy * cx);
        m[12] = offset[0];
        m[13] = offset[1];
        m[14] = offset[2];
        return m;
    }
}
