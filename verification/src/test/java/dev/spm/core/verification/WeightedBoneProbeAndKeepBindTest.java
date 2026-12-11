package dev.spm.core.verification;

import dev.spm.core.api.*;
import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.skeleton.BoneWeightProbe;
import dev.spm.core.api.skeleton.MissingBonePolicy;
import dev.spm.core.api.skeleton.SkeletonBinding;
import dev.spm.core.parser.SpmModelParser;
import dev.spm.core.render.cpu.BindMatrices;
import dev.spm.core.render.cpu.BoneEvaluator;
import dev.spm.core.render.cpu.SkinningRenderer;
import dev.spm.core.runtime.CpuFrame;
import dev.spm.core.runtime.ModelFrameRenderer;
import dev.spm.core.scene.ClipOps;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Cross-module verification for C24-6:
 * <ul>
 *   <li>Real {@link BoneWeightProbe} backed by {@link SkinningRig} / {@link ModelAsset}.</li>
 *   <li>{@link MissingBonePolicy#KEEP_BIND_IF_WEIGHTED} across {@code api} -> {@code scene}
 *       ({@link ClipOps}) -> {@code runtime} ({@link ModelFrameRenderer}).</li>
 *   <li>Cached {@link BindMatrices} and zero-alloc {@code SkinTransforms} bit-identical parity.</li>
 * </ul>
 */
class WeightedBoneProbeAndKeepBindTest {

    private static byte[] buildWeightedHumanoidGltf() {
        // 3 nodes: 0=Body (weighted), 1=RightArm (weighted), 2=Head (unweighted)
        // 3 vertices bound to joints 0 and 1 ONLY; joint 2 (Head) has 0 vertex weight.
        ByteBuffer buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        // Positions: 3 * 3 floats = 36 bytes (offset 0)
        float[] pos = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        for (float v : pos) buf.putFloat(v);
        // Normals: 3 * 3 floats = 36 bytes (offset 36)
        float[] nrm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        for (float v : nrm) buf.putFloat(v);
        // Indices: 3 unsigned shorts = 6 bytes + 2 pad = 8 bytes (offset 72)
        buf.putShort((short) 0).putShort((short) 1).putShort((short) 2).putShort((short) 0);
        // JOINTS_0: 3 * 4 ubytes = 12 bytes (offset 80)
        buf.put(new byte[]{0, 1, 0, 0,  0, 1, 0, 0,  1, 0, 0, 0});
        // WEIGHTS_0: 3 * 4 floats = 48 bytes (offset 92)
        float[] w = {0.75f, 0.25f, 0, 0,  0.5f, 0.5f, 0, 0,  1.0f, 0, 0, 0};
        for (float v : w) buf.putFloat(v);
        // IBMs: 3 * 16 floats = 192 bytes (offset 140)
        float[] id = {1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};
        for (int j = 0; j < 3; j++) for (float v : id) buf.putFloat(v);
        int byteLen = buf.position();
        byte[] bin = new byte[byteLen];
        buf.flip();
        buf.get(bin);
        String b64 = Base64.getEncoder().encodeToString(bin);
        String json = """
                {
                  "asset": {"version": "2.0"},
                  "scene": 0,
                  "scenes": [{"nodes": [0, 3]}],
                  "nodes": [
                    {"name": "Body", "children": [1, 2]},
                    {"name": "RightArm", "translation": [0.5, 1.0, 0.0]},
                    {"name": "Head", "translation": [0.0, 1.5, 0.0]},
                    {"name": "MeshNode", "mesh": 0, "skin": 0}
                  ],
                  "skins": [{"joints": [0, 1, 2], "inverseBindMatrices": 5}],
                  "meshes": [{
                    "name": "AvatarMesh",
                    "primitives": [{
                      "attributes": {"POSITION": 0, "NORMAL": 1, "JOINTS_0": 3, "WEIGHTS_0": 4},
                      "indices": 2
                    }]
                  }],
                  "buffers": [{"uri": "data:application/octet-stream;base64,%s", "byteLength": %d}],
                  "bufferViews": [
                    {"buffer": 0, "byteOffset": 0, "byteLength": 36},
                    {"buffer": 0, "byteOffset": 36, "byteLength": 36},
                    {"buffer": 0, "byteOffset": 72, "byteLength": 6},
                    {"buffer": 0, "byteOffset": 80, "byteLength": 12},
                    {"buffer": 0, "byteOffset": 92, "byteLength": 48},
                    {"buffer": 0, "byteOffset": 140, "byteLength": 192}
                  ],
                  "accessors": [
                    {"bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3", "min": [0,0,0], "max": [1,1,0]},
                    {"bufferView": 1, "componentType": 5126, "count": 3, "type": "VEC3"},
                    {"bufferView": 2, "componentType": 5123, "count": 3, "type": "SCALAR"},
                    {"bufferView": 3, "componentType": 5121, "count": 3, "type": "VEC4"},
                    {"bufferView": 4, "componentType": 5126, "count": 3, "type": "VEC4"},
                    {"bufferView": 5, "componentType": 5126, "count": 3, "type": "MAT4"}
                  ]
                }
                """.formatted(b64, byteLen);
        return json.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void realBoneWeightProbeDrivesKeepBindIfWeightedAcrossParserSceneAndRuntime() throws Exception {
        byte[] bytes = buildWeightedHumanoidGltf();
        var key = new ResourceKey("weighted-humanoid.gltf");
        var budget = new ResourceBudget(32L << 20);
        var token = new CancellationToken();
        var request = new ImportRequest(
                new ModelSource("weighted-humanoid", key, k -> new java.io.ByteArrayInputStream(bytes)),
                FormatHint.GLTF, DecodePolicy.conservative(), budget, token);
        try (var imported = new SpmModelParser().importModel(request)) {
            ModelAsset asset = imported.models().get(0).asset();
            assertTrue(asset.skinningRig().isPresent());
            assertTrue(asset.skinningRig().orElseThrow().hasWeights());

            BoneWeightProbe probe = BoneWeightProbe.fromModelAsset(asset);
            assertTrue(probe.isWeighted("Body"));
            assertTrue(probe.isWeighted("RightArm"));
            assertFalse(probe.isWeighted("Head"));
            assertFalse(probe.isWeighted("NonExistent"));

            SkeletonBinding binding = SkeletonBinding.resolve(asset.document().skeleton(), probe);
            // RightForearm is missing, parentFallback is RightArm which IS weighted -> KEEP_BIND_IF_WEIGHTED holds bind pose!
            SkeletonBinding.Resolution armRes = binding.resolveTarget(
                    BoneSemantic.RIGHT_FOREARM, MissingBonePolicy.KEEP_BIND_IF_WEIGHTED);
            assertTrue(armRes.keepBindPose(), "Weighted ancestor RightArm must trigger keepBindPose");
            assertFalse(armRes.isResolved(), "keepBindPose resolution must omit track rather than mutating ancestor");
            assertEquals("RightArm", armRes.targetBone());

            // Compare against ClipOps.retarget: track targeting missing RightForearm is dropped under KEEP_BIND_IF_WEIGHTED,
            // while Head track retargets normally.
            var foreArmTrack = new ClipOps.BoneTrack("RightForearm",
                    List.of(new ClipOps.Keyframe(0.0, new Object[]{45.0, 0.0, 0.0})),
                    List.of(), List.of());
            var headTrack = new ClipOps.BoneTrack("Head",
                    List.of(new ClipOps.Keyframe(0.0, new Object[]{10.0, 20.0, 0.0})),
                    List.of(), List.of());
            var sourceClip = new ClipOps.TrackClip("wave", 1.0, false, List.of(foreArmTrack, headTrack));
            ClipOps.TrackClip retargeted = ClipOps.retarget(
                    sourceClip, binding, MissingBonePolicy.KEEP_BIND_IF_WEIGHTED);
            assertEquals(1, retargeted.bones().size());
            assertEquals("Head", retargeted.bones().get(0).boneName());

            // Render frame through ModelFrameRenderer and verify repeated cached bind frames stay bit-identical.
            BonePose bindPose = asset.document().bindPose();
            var rig = asset.skinningRig().orElseThrow();
            try (CpuFrame f1 = ModelFrameRenderer.render(asset, bindPose, rig, SkinState.rest(), budget, token);
                 CpuFrame f2 = ModelFrameRenderer.render(asset, bindPose, rig, SkinState.rest(), budget, token)) {
                assertEquals(f1.meshes().size(), f2.meshes().size());
                assertArrayEquals(f1.meshes().get(0).vertices().positions(), f2.meshes().get(0).vertices().positions());
                assertArrayEquals(f1.meshes().get(0).vertices().normals(), f2.meshes().get(0).vertices().normals());
            }
        }
    }

    @Test
    void cachedBindMatricesAndDerivedInverseBindStayBitIdenticalAcrossFrames() {
        var skeleton = new Skeleton(List.of("root", "child"), new int[]{-1, 0}, new float[]{0, 0, 0, 0, 1, 0});
        var bindPose = new BonePose(
                new float[]{0.2f, -0.3f, 0.1f, 0.4f, 0.1f, -0.2f},
                new float[]{0.5f, 1.0f, -0.25f, 0.1f, 0.2f, 0.3f},
                new float[]{1, 1, 1, 1, 1, 1},
                new boolean[]{false, false}, new boolean[]{false, false}, new int[]{0, 0});
        BoneMatrices fresh = BindMatrices.evaluate(skeleton, bindPose);
        BoneMatrices cached1 = BindMatrices.evaluateCached(skeleton, bindPose);
        BoneMatrices cached2 = BindMatrices.evaluateCached(skeleton, bindPose);
        assertSame(cached1, cached2);
        for (int b = 0; b < 2; b++) {
            assertArrayEquals(BindMatrices.inverse(fresh, b), BindMatrices.inverse(cached1, b));
        }

        var pose = new BonePose(
                new float[]{0.5f, 0.2f, -0.4f, -0.3f, 0.6f, 0.1f},
                new float[]{0.5f, 1.0f, -0.25f, 0.2f, 0.3f, 0.4f},
                new float[]{1, 1, 1, 1, 1, 1},
                new boolean[]{false, false}, new boolean[]{false, false}, new int[]{0, 0});
        BoneMatrices poseMat = BoneEvaluator.evaluate(skeleton, pose);
        var batch = new VertexBatch(
                new float[]{0.2f, 0.8f, 0.1f, -0.3f, 1.2f, 0.4f},
                new float[]{0, 1, 0, 1, 0, 0},
                new int[]{0, 1});
        var weights = SkinWeights.of(2,
                new int[][]{{0, 1}, {1, 0}},
                new float[][]{{0.6f, 0.4f}, {0.7f, 0.3f}});
        var skinBdef = new MeshSkin.Weighted(weights, SkinningMethod.BDEF);
        var skinQdef = new MeshSkin.Weighted(weights, SkinningMethod.QDEF);

        VertexBatch r1 = SkinningRenderer.transform(batch, skinBdef, poseMat, cached1, MorphWeights.none(0));
        VertexBatch r2 = SkinningRenderer.transform(batch, skinBdef, poseMat, cached1, MorphWeights.none(0));
        assertArrayEquals(r1.positions(), r2.positions());
        assertArrayEquals(r1.normals(), r2.normals());

        VertexBatch q1 = SkinningRenderer.transform(batch, skinQdef, poseMat, cached1, MorphWeights.none(0));
        VertexBatch q2 = SkinningRenderer.transform(batch, skinQdef, poseMat, cached1, MorphWeights.none(0));
        assertArrayEquals(q1.positions(), q2.positions());
        assertArrayEquals(q1.normals(), q2.normals());
    }
}
