package dev.spm.core.render.cpu;

import dev.spm.core.api.BoneMatrices;
import dev.spm.core.api.BonePose;
import dev.spm.core.api.Skeleton;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/**
 * Bind-pose world transforms and their inverses. Skinning always composes a pose transform with the
 * <em>inverse</em> of the same bone's bind transform, so a model whose bind pose is not the identity
 * still skins from its authored rest shape.
 *
 * <p>Bind matrices and per-bone inverse bind matrices are cached weakly by immutable
 * {@link BonePose} / {@link BoneMatrices} identity so steady-state weighted frames avoid repeating
 * bind hierarchy evaluation and 4x4 affine inversions every frame while automatically releasing
 * cache entries when a model is unloaded.</p>
 */
public final class BindMatrices {
    private static final Map<BonePose, BindCacheEntry> BIND_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<BoneMatrices, InverseCache> INVERSE_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final class BindCacheEntry {
        final WeakReference<Skeleton> skeleton;
        final BoneMatrices matrices;

        BindCacheEntry(Skeleton skeleton, BoneMatrices matrices) {
            this.skeleton = new WeakReference<>(skeleton);
            this.matrices = matrices;
        }
    }

    static final class InverseCache {
        private static final byte UNCOMPUTED = 0;
        private static final byte VALID = 1;
        private static final byte MISSING_ZERO = 2;

        private final byte[] state;
        private final float[] inverses;

        InverseCache(int boneCount) {
            this.state = new byte[boneCount];
            this.inverses = new float[Math.multiplyExact(boneCount, 16)];
        }

        synchronized boolean copyOrCompute(BoneMatrices bind, int bone, float[] scratch, float[] out, int outOff) {
            byte s = state[bone];
            if (s == VALID) {
                System.arraycopy(inverses, bone * 16, out, outOff, 16);
                return true;
            }
            if (s == MISSING_ZERO) {
                return false;
            }
            for (int element = 0; element < 16; element++) {
                scratch[element] = bind.matrix(bone, element);
            }
            float[] inv = SkinMath.invertAffine(scratch);
            if (inv == null) {
                state[bone] = MISSING_ZERO;
                return false;
            }
            System.arraycopy(inv, 0, inverses, bone * 16, 16);
            state[bone] = VALID;
            System.arraycopy(inv, 0, out, outOff, 16);
            return true;
        }
    }

    private BindMatrices() {}

    /** Bind-pose world matrices: exactly the bone evaluation of the document bind pose. */
    public static BoneMatrices evaluate(Skeleton skeleton, BonePose bindPose) {
        return BoneEvaluator.evaluate(skeleton, bindPose);
    }

    /**
     * Returns cached bind-pose world matrices for an immutable {@code (skeleton, bindPose)} pair,
     * computing them once on first access and releasing them automatically when the model is GC'd.
     */
    public static BoneMatrices evaluateCached(Skeleton skeleton, BonePose bindPose) {
        Objects.requireNonNull(skeleton, "skeleton");
        Objects.requireNonNull(bindPose, "bindPose");
        BindCacheEntry existing = BIND_CACHE.get(bindPose);
        if (existing != null && existing.skeleton.get() == skeleton) {
            return existing.matrices;
        }
        BoneMatrices computed = BoneEvaluator.evaluate(skeleton, bindPose);
        BIND_CACHE.put(bindPose, new BindCacheEntry(skeleton, computed));
        return computed;
    }

    /**
     * Inverse of one bind transform, or {@code null} when that bone has no bind transform at all
     * (a bind pose that zero-scales or hides the bone's parent chain). Callers that reference such a
     * bone must refuse rather than skin against the identity.
     */
    public static float[] inverse(BoneMatrices bind, int bone) {
        Objects.requireNonNull(bind, "bind");
        float[] out = new float[16];
        float[] scratch = new float[16];
        return cachedInverseInto(bind, bone, scratch, out, 0) ? out : null;
    }

    static InverseCache inverseCacheFor(BoneMatrices bind) {
        synchronized (INVERSE_CACHE) {
            InverseCache cache = INVERSE_CACHE.get(bind);
            if (cache == null) {
                cache = new InverseCache(bind.boneCount());
                INVERSE_CACHE.put(bind, cache);
            }
            return cache;
        }
    }

    static boolean cachedInverseInto(BoneMatrices bind, int bone, float[] scratch, float[] out, int outOff) {
        return inverseCacheFor(bind).copyOrCompute(bind, bone, scratch, out, outOff);
    }
}
