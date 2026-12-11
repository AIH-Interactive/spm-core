package dev.spm.core.verification;

import dev.spm.core.api.*;
import dev.spm.core.render.cpu.BindMatrices;
import dev.spm.core.render.cpu.BoneEvaluator;
import dev.spm.core.render.cpu.SkinningRenderer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * G1-P0 weighted-skinning benchmark gate ({@code WEIGHTED_BASELINE.md}).
 * Runs a lightweight verification in normal CI and prints full order-statistic microbenchmarks
 * when {@code -Dspm.bench.weighted=true} is supplied.
 */
class WeightedSkinningBenchTest {

    private static Skeleton buildChainSkeleton(int bones) {
        List<String> names = new ArrayList<>(bones);
        int[] parents = new int[bones];
        float[] pivots = new float[bones * 3];
        for (int i = 0; i < bones; i++) {
            names.add("bone_" + i);
            parents[i] = i == 0 ? -1 : (i - 1) / 2;
            pivots[i * 3 + 1] = 0.05f * (i % 8);
        }
        return new Skeleton(names, parents, pivots);
    }

    private static BonePose buildPose(int bones, float phase) {
        float[] rot = new float[bones * 3];
        float[] pos = new float[bones * 3];
        float[] scl = new float[bones * 3];
        Arrays.fill(scl, 1.0f);
        for (int i = 0; i < bones; i++) {
            rot[i * 3] = 0.15f * (float) Math.sin(phase + i * 0.2);
            rot[i * 3 + 1] = 0.10f * (float) Math.cos(phase + i * 0.13);
            pos[i * 3 + 1] = 0.01f * (i % 5);
        }
        return new BonePose(rot, pos, scl, new boolean[bones], new boolean[bones], new int[bones]);
    }

    private static VertexBatch buildVertices(int verts, int bones) {
        float[] pos = new float[verts * 3];
        float[] nrm = new float[verts * 3];
        int[] boneIdx = new int[verts];
        for (int v = 0; v < verts; v++) {
            pos[v * 3] = (v % 64) * 0.02f;
            pos[v * 3 + 1] = (v / 64) * 0.02f;
            pos[v * 3 + 2] = ((v * 7) % 19) * 0.01f;
            nrm[v * 3 + 2] = 1.0f;
            boneIdx[v] = v % bones;
        }
        return new VertexBatch(pos, nrm, boneIdx);
    }

    private static SkinWeights buildWeighted4(int verts, int bones) {
        int[][] idx = new int[verts][4];
        float[][] w = new float[verts][4];
        for (int v = 0; v < verts; v++) {
            int b0 = v % bones;
            int b1 = (b0 + 1) % bones;
            int b2 = (b0 + 2) % bones;
            int b3 = (b0 + 3) % bones;
            idx[v][0] = b0; idx[v][1] = b1; idx[v][2] = b2; idx[v][3] = b3;
            w[v][0] = 0.50f; w[v][1] = 0.25f; w[v][2] = 0.15f; w[v][3] = 0.10f;
        }
        return SkinWeights.of(bones, idx, w);
    }

    private static float[] buildExplicitIbm(BoneMatrices bind) {
        int bones = bind.boneCount();
        float[] ibm = new float[bones * 16];
        for (int b = 0; b < bones; b++) {
            float[] inv = BindMatrices.inverse(bind, b);
            System.arraycopy(inv, 0, ibm, b * 16, 16);
        }
        return ibm;
    }

    private static long[] measure(Runnable work, int warmup, int rounds) {
        for (int i = 0; i < warmup; i++) work.run();
        long[] samples = new long[rounds];
        for (int i = 0; i < rounds; i++) {
            long t0 = System.nanoTime();
            work.run();
            samples[i] = System.nanoTime() - t0;
        }
        Arrays.sort(samples);
        return samples;
    }

    @Test
    void weightedSkinningBaselineGate() {
        boolean fullBench = Boolean.getBoolean("spm.bench.weighted") || "1".equals(System.getenv("SPM_BENCH_WEIGHTED"));
        int[][] configs = fullBench
                ? new int[][]{{64, 4096}, {64, 16384}, {128, 32768}}
                : new int[][]{{16, 256}};
        int warmup = fullBench ? 120 : 5;
        int rounds = fullBench ? 100 : 5;

        for (int[] cfg : configs) {
            int bones = cfg[0], verts = cfg[1];
            Skeleton skel = buildChainSkeleton(bones);
            BonePose bindPose = buildPose(bones, 0.0f);
            BonePose animPose = buildPose(bones, 1.2f);
            BoneMatrices bind = BindMatrices.evaluateCached(skel, bindPose);
            BoneMatrices pose = BoneEvaluator.evaluate(skel, animPose);
            VertexBatch batch = buildVertices(verts, bones);
            SkinWeights weights = buildWeighted4(verts, bones);
            float[] ibm = buildExplicitIbm(bind);

            MeshSkin.Weighted bdefDerived = new MeshSkin.Weighted(weights, SkinningMethod.BDEF);
            MeshSkin.Weighted bdefExplicit = new MeshSkin.Weighted(weights, SkinningMethod.BDEF, List.of(), SdefParameters.none(), ibm);
            MeshSkin.Weighted qdefExplicit = new MeshSkin.Weighted(weights, SkinningMethod.QDEF, List.of(), SdefParameters.none(), ibm);

            VertexBatch out1 = SkinningRenderer.transform(batch, bdefDerived, pose, bind, MorphWeights.none(0));
            VertexBatch out2 = SkinningRenderer.transform(batch, bdefExplicit, pose, bind, MorphWeights.none(0));
            assertEquals(verts, out1.vertexCount());
            assertArrayEquals(out1.positions(), out2.positions(), 1e-6f);

            long[] sBdefDerived = measure(() -> SkinningRenderer.transform(batch, bdefDerived, pose, bind, MorphWeights.none(0)), warmup, rounds);
            long[] sBdefExplicit = measure(() -> SkinningRenderer.transform(batch, bdefExplicit, pose, bind, MorphWeights.none(0)), warmup, rounds);
            long[] sQdefExplicit = measure(() -> SkinningRenderer.transform(batch, qdefExplicit, pose, bind, MorphWeights.none(0)), warmup, rounds);
            // Also measure uncached BindMatrices.evaluate + fresh BoneMatrices inverse cost for comparison
            long[] sUncachedBind = measure(() -> {
                BoneMatrices freshBind = BindMatrices.evaluate(skel, bindPose);
                SkinningRenderer.transform(batch, bdefDerived, pose, freshBind, MorphWeights.none(0));
            }, Math.min(warmup, 40), Math.min(rounds, 40));

            if (fullBench) {
                printStat("BDEF_derived_cached", bones, verts, sBdefDerived);
                printStat("BDEF_explicit_ibm", bones, verts, sBdefExplicit);
                printStat("QDEF_explicit_ibm", bones, verts, sQdefExplicit);
                printStat("BDEF_uncached_bind", bones, verts, sUncachedBind);
            }
        }
    }

    private static void printStat(String label, int bones, int verts, long[] sortedNs) {
        int n = sortedNs.length;
        double p50 = sortedNs[n / 2] / 1_000.0;
        double p95 = sortedNs[(int) (n * 0.95)] / 1_000.0;
        double min = sortedNs[0] / 1_000.0;
        double max = sortedNs[n - 1] / 1_000.0;
        double mvertsPerSec = verts / (p50 * 1.0);
        System.out.printf("[WEIGHTED-BENCH] %-22s bones=%3d verts=%5d p50=%8.1f us p95=%8.1f us min=%8.1f us max=%8.1f us throughput=%.2f Mverts/s%n",
                label, bones, verts, p50, p95, min, max, mvertsPerSec);
    }
}
