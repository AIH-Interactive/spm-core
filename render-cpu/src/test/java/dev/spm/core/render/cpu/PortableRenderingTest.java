package dev.spm.core.render.cpu;

import dev.spm.core.api.*;
import java.nio.*;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class PortableRenderingTest {
    private final ResourceBudget budget = new ResourceBudget(64L << 20);
    private final CancellationToken token = new CancellationToken();
    private final PageLimits limits = new PageLimits(2, 4, 128, 16, 1024);
    private final CompileOptions options = new CompileOptions(0, 0, limits, 16, 4, false);
    private final Skeleton rig = new Skeleton(List.of("child", "root"), new int[]{1,-1}, new float[6]);
    private final float[] root = {1,0,0,0, 0,1,0,0, 0,0,1,0, 2,3,4,1};

    @Test void leaseAndSnapshotAgree() {
        var pose = new BonePose(new float[6], new float[6], new float[]{1,1,1,-1,2,3},
                new boolean[]{false,true}, new boolean[2], new int[]{9,255}, new int[]{123,456});
        assertArrayEquals(new int[]{1,0}, MeshPartSelection.parentFirst(rig, i -> true));
        var expected = BoneEvaluator.evaluate(rig, pose, root);
        try (var work = new BoneWorkspace(2, budget)) {
            var frame = BoneEvaluator.evaluateInto(rig, pose, root, work, token);
            assertThrows(IllegalStateException.class, () -> BoneEvaluator.evaluateInto(rig, pose, root, work, token));
            assertThrows(IllegalStateException.class, work::close);
            var buf = FloatBuffer.allocate(32);
            frame.copyTransformsTo(buf);
            assertArrayEquals(expected.transforms(), buf.array());
            assertEquals(2f, buf.get(12));
            var normals = FloatBuffer.allocate(18);
            frame.copyNormalsTo(normals);
            assertArrayEquals(expected.normals(), normals.array());
            var positions = FloatBuffer.allocate(6);
            frame.copyLocatorsTo(0,2,positions);
            assertArrayEquals(expected.locatorPositions(), positions.array());
            assertTrue(frame.visible(0));
            assertFalse(frame.visible(1));
            assertEquals(9, frame.glow(0));
            assertEquals(456, frame.colorRgba(1));
            buf.position(1);
            assertThrows(BufferOverflowException.class, () -> frame.copyTransformsTo(buf));
            assertEquals(1, buf.position());
            assertThrows(ReadOnlyBufferException.class, () -> frame.copyNormalsTo(buf.asReadOnlyBuffer()));
            frame.close();
            try (var next = BoneEvaluator.evaluateInto(rig, BonePose.identity(2), root, 0, work, token)) {
                frame.close();
                assertThrows(IllegalStateException.class, frame::boneCount);
                assertFalse(next.visible(1));
                next.copyTransformsTo(1,1,buf.clear());
                assertEquals(0f, buf.get(12));
            }
            token.cancel();
            assertThrows(CancellationException.class, () -> BoneEvaluator.evaluateInto(rig, pose, root, work, token));
        }
        assertEquals(0, budget.used());
    }

    @Test void pageBoundaries() {
        for (int n = 0; n <= 3; n++) {
            var pages = BonePagePlanner.plan(n, limits).palettes();
            assertEquals((n+1)/2, pages.size());
            assertEquals(n, pages.stream().mapToInt(List::size).sum());
        }
        assertThrows(UnsupportedOperationException.class, () -> BonePagePlanner.plan(Integer.MAX_VALUE, limits));
        assertThrows(ArithmeticException.class, () -> new DrawCommand(0,0,0,0,0,false,2147483646,3));
    }

    @Test void shaderThresholdAndStableOrder() {
        var ranges = List.of(span(0,0,0), span(3,1,0), span(6,0,0), span(9,1,1));
        var visible = new DrawPlanner.Options(51, false, true);
        var clipped = DrawPlanner.plan(ranges, i -> i == 0, DrawFilter.ALL, visible);
        assertEquals(List.of(0,6), clipped.commands().stream().map(DrawCommand::firstIndex).toList());
        assertEquals(0, DrawPlanner.plan(ranges, i -> false, DrawFilter.ALL, visible).indexCount());
        for (int threshold : new int[]{49,50,51}) {
            var plan = DrawPlanner.plan(ranges, i -> i == 0, DrawFilter.ALL,
                    new DrawPlanner.Options(threshold,true,true));
            assertEquals(threshold > 50 ? 12 : 6, plan.indexCount());
        }
        assertEquals(2, DrawPlanner.plan(ranges, i -> true, DrawFilter.ALL, visible).commands().size());
        assertEquals(0, DrawPlanner.plan(ranges, i -> true,
                MeshPartSelection.filter(i -> true, i -> true, false), visible).indexCount());
    }

    private BoneSpan span(int first, int bone, int page) {
        return new BoneSpan(new DrawCommand(0,page,0,0,0,true,first,3), List.of(bone));
    }

    private ModelDocument.Mesh triangle(int n) {
        return new ModelDocument.Mesh("triangle", new VertexBatch(new float[n*3], new float[n*3], new int[n]),
                new float[n*2], new int[]{0,1,n-1}, List.of(), new ModelDocument.Bounds(0,0,0,0,0,0), 0);
    }

    private MeshSource source(int n, MeshSkin skin) {
        return new MeshSource("test",2,List.of(new MeshSource.Section(triangle(n),skin,1,2,true)));
    }

    @Test void weightedTriangleAndCache() {
        var weights = SkinWeights.of(2, new int[][]{{1,0},{0},{1}}, new float[][]{{.25f,.75f},{1},{1}});
        var source = source(3, new MeshSkin.Weighted(weights, SkinningMethod.BDEF));
        var cache = new MeshCache();
        var mesh = cache.get(source,options,budget,token);
        assertSame(mesh, cache.get(source,options,budget,token));
        assertEquals(List.of(List.of(1,0)), mesh.layout().palettes());
        assertEquals(List.of(new CompiledMesh.Influence(0,.25f), new CompiledMesh.Influence(1,.75f)),
                mesh.corners(0).get(0).influences());
        assertEquals(3, DrawPlanner.plan(mesh, i -> i == 0, DrawFilter.ALL,
                new DrawPlanner.Options(0,false,true)).indexCount());
        assertEquals(mesh.corners(0),MeshCompiler.compile(source,options,budget,token).corners(0));
        var small = new CompileOptions(0,0,new PageLimits(1,2,16,16,32),16,4,false);
        assertThrows(UnsupportedOperationException.class, () -> MeshCompiler.compile(source,small,budget,token));
        assertEquals(0,budget.used());
        cache.reload(1);
        assertThrows(IllegalStateException.class, () -> cache.get(source,options,budget,token));
    }

    @Test void unsignedIndexBoundaryAndWinding() {
        var rigid = MeshSkin.Rigid.INSTANCE;
        assertEquals(65535, MeshCompiler.compile(source(65536,rigid),options,budget,token).corners(0).get(2).vertex());
        var large = source(65537,rigid);
        assertThrows(UnsupportedOperationException.class, () -> MeshCompiler.compile(large,options,budget,token));
        var wide = new CompileOptions(0,0,limits,32,4,true);
        assertEquals(65536, MeshCompiler.compile(large,wide,budget,token).corners(0).get(1).vertex());
        assertThrows(ResourceBudgetExceededException.class, () ->
                MeshCompiler.compile(large,wide,new ResourceBudget(1),token));
        assertEquals(0,budget.used());
    }
}
