package dev.spm.core.runtime;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.Skeleton;
import dev.spm.core.scene.CodedAnimationCollection;
import dev.spm.core.scene.CodedControllerCommand;
import dev.spm.core.scene.CodedControllerDefinition;
import dev.spm.core.scene.CodedLoopMode;
import dev.spm.core.scene.CodedPoseFrame;
import dev.spm.core.scene.MolangBindings;
import dev.spm.core.scene.MolangException;
import dev.spm.core.scene.MolangHooks;
import dev.spm.core.scene.MolangProgram;
import dev.spm.core.scene.MolangValue;
import dev.spm.core.scene.MolangVariableScope;
import dev.spm.core.scene.PoseAnimationLibrary;
import dev.spm.core.scene.PoseControllerDefinition;
import dev.spm.core.scene.PreanalysisBundle;
import dev.spm.core.scene.SceneInputs;
import dev.spm.core.scene.ScriptBudget;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnimationBatchEvaluatorTest {
    private static final long STEP_NS = 16_666_667L;
    private static volatile long isolatedAfterPoolCost = -1;

    private static ModelDocument.JsonObject obj(Object... kv) {
        Map<String, ModelDocument.JsonValue> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], toJson(kv[i + 1]));
        }
        return new ModelDocument.JsonObject(map);
    }

    private static ModelDocument.JsonValue toJson(Object value) {
        if (value instanceof ModelDocument.JsonValue jv) return jv;
        if (value instanceof String s) return new ModelDocument.JsonString(s);
        if (value instanceof Number n) return new ModelDocument.JsonNumber(n.doubleValue());
        if (value instanceof Boolean b) return new ModelDocument.JsonBoolean(b);
        if (value instanceof List<?> list) {
            List<ModelDocument.JsonValue> items = new ArrayList<>(list.size());
            for (Object item : list) items.add(toJson(item));
            return new ModelDocument.JsonArray(items);
        }
        throw new IllegalArgumentException("Unsupported JSON test value: " + value);
    }

    private static PreanalysisBundle buildSampleBundle() {
        var skeleton = new Skeleton(List.of("root", "head", "arm"), new int[]{-1, 0, 0},
                new float[]{0, 0, 0, 0, 1.5f, 0, 0.3f, 1.2f, 0});
        var bind = BonePose.identity(3);
        var doc = new ModelDocument("batch_model", "ysm-raw-v2", skeleton, List.of(), bind, List.of(), List.of(),
                obj("animations", obj(
                        "dance", obj(
                                "loop", true,
                                "animation_length", 1.0,
                                "timeline", obj("0", List.of(
                                        "v.step_count = (v.step_count ?? 0) + 1;",
                                        "v.roll = math.random(0, 100);",
                                        "v.spring = ysm.first_order('s', q.target_angle, 0.25);",
                                        "v.scaled = fn.scale_val(v.spring, q.entity_scale);")),
                                "bones", obj(
                                        "head", obj("rotation", List.of("v.scaled", "v.roll * 0.1", 0)),
                                        "arm", obj("position", List.of(0, "v.step_count * 0.5", 0)))))));
        var budget = new ScriptBudget(1_000_000, 128, new CancellationToken());
        var lib = PoseAnimationLibrary.fromModel(doc, budget);
        var ctrl = PoseControllerDefinition.decode(obj("animation_controllers",
                obj("ctrl_main", obj("states", obj("default", obj("animations", List.of("dance")))))),
                "ctrl_main", lib, budget);
        var defs = List.of(CodedControllerDefinition.hostDriven("ctrl_main", 0, false, ctrl));
        var fns = Map.of("scale_val", MolangProgram.compile("return args[0] * args[1];"));
        return PreanalysisBundle.compile("sha256:batch-test", skeleton, bind, lib,
                Map.of("ctrl_main", ctrl), defs, fns, MolangHooks.empty());
    }

    @Test
    void parallelBatchEvaluationIsBitIdenticalToSerialAcrossEntitiesAndFrames() {
        PreanalysisBundle bundle = buildSampleBundle();
        int entityCount = 64;
        List<CodedAnimationCollection> serialEntities = new ArrayList<>(entityCount);
        List<CodedAnimationCollection> parallelEntities = new ArrayList<>(entityCount);
        for (int i = 0; i < entityCount; i++) {
            serialEntities.add(bundle.createCodedCollection(12, 1000L + i, bundle.createVariableScope()));
            parallelEntities.add(bundle.createCodedCollection(12, 1000L + i, bundle.createVariableScope()));
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int frame = 0; frame < 15; frame++) {
                long now = frame * STEP_NS;
                List<AnimationBatchEvaluator.Task> serialTasks = new ArrayList<>(entityCount);
                List<AnimationBatchEvaluator.Task> parallelTasks = new ArrayList<>(entityCount);
                for (int i = 0; i < entityCount; i++) {
                    var inputs = new SceneInputs(Map.of(
                            "target_angle", (double) ((i + 1) * 5 + frame),
                            "entity_scale", 0.5 + (i % 7) * 0.25));
                    serialTasks.add(AnimationBatchEvaluator.Task.of(serialEntities.get(i), frame, now, inputs));
                    parallelTasks.add(AnimationBatchEvaluator.Task.of(parallelEntities.get(i), frame, now, inputs));
                }
                List<AnimationBatchEvaluator.Result> serialResults = AnimationBatchEvaluator.evaluateBatch(serialTasks);
                List<AnimationBatchEvaluator.Result> parallelResults = AnimationBatchEvaluator.evaluateBatch(parallelTasks, pool);

                assertEquals(entityCount, parallelResults.size());
                for (int i = 0; i < entityCount; i++) {
                    var sr = serialResults.get(i);
                    var pr = parallelResults.get(i);
                    assertTrue(sr.succeeded());
                    assertTrue(pr.succeeded());
                    assertEquals(sr.remainingSteps(), pr.remainingSteps(), "remainingSteps mismatch for entity " + i);
                    assertPoseBitIdentical(sr.frame(), pr.frame(), i, frame);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sharedScopeFallsBackToSerialWithoutCorruptionAndBudgetFailureDoesNotLeakThreadState() {
        PreanalysisBundle bundle = buildSampleBundle();
        MolangVariableScope sharedScope = bundle.createVariableScope();
        var a = bundle.createCodedCollection(12, 1L, sharedScope);
        var b = bundle.createCodedCollection(12, 2L, sharedScope);
        var inputs = new SceneInputs(Map.of("target_angle", 10.0, "entity_scale", 1.0));
        var tasks = List.of(
                AnimationBatchEvaluator.Task.of(a, 0, 0, inputs),
                AnimationBatchEvaluator.Task.of(b, 0, 0, inputs));
        assertFalse(AnimationBatchEvaluator.areTasksIsolated(tasks));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var results = AnimationBatchEvaluator.evaluateBatch(tasks, pool);
            assertTrue(results.get(0).succeeded());
            assertTrue(results.get(1).succeeded());

            // The unmodified sample dance fits in a normal frame. Use a genuinely budget-bound
            // animation for the failure half, not a few fixed steps that never exhaust it.
            var microFrame = new Skeleton(List.of("root"), new int[]{-1}, new float[]{0,0,0});
            var microDocument = new ModelDocument("budget", "ysm-raw-v2", microFrame,
                    List.of(), BonePose.identity(1), List.of(), List.of(), obj("animations", obj("bounded", obj(
                    "loop", true, "animation_length", 1.0, "timeline", obj("0", "loop(5000, { v.n = (v.n ?? 0) + 1; });")))));
            var microLib = PoseAnimationLibrary.fromModel(microDocument, new ScriptBudget(1_000_000, 128, new CancellationToken()));
            var microCtrl = PoseControllerDefinition.decode(obj("animation_controllers", obj("bounded",
                    obj("states", obj("default", obj("animations", List.of("bounded")))))),
                    "bounded", microLib, new ScriptBudget(1_000_000, 128, new CancellationToken()));
            var budgetDefs = List.of(CodedControllerDefinition.hostDriven("bounded", 0, false, microCtrl));
            var budgetRuntime = PreanalysisBundle.compile("sha256:batch-budget", microFrame, BonePose.identity(1),
                    microLib, Map.of("bounded", microCtrl), budgetDefs, Map.of(), MolangHooks.empty());
            var tinyBundle = bundle.createVariableScope();
            var healthyBundle = bundle.createVariableScope();
            var tiny = budgetRuntime.createCodedCollection(12, 3L, tinyBundle);
            var healthy = bundle.createCodedCollection(12, 4L, healthyBundle);
            var mixed = List.of(
                    new AnimationBatchEvaluator.Task(tiny, 0, 0, new SceneInputs(Map.of()), 500L, 128, new CancellationToken()),
                    AnimationBatchEvaluator.Task.of(healthy, 0, 0, inputs));
            var mixedResults = AnimationBatchEvaluator.evaluateBatch(mixed, pool);
            isolatedAfterPoolCost=healthy.lastCost().totalChargedSteps();
            // The primary was contained by its own quota: its outer frame still publishes the safe
            // fallback (remaining 59). Inspect attribution, not an API exception absent by design.
            Objects.requireNonNull(mixedResults.get(0).frame());
            var failedCost=tiny.lastCost().controllers().get(0);
            assertTrue(failedCost.degraded(),"the exhausted 500-step program is degraded independently");
            assertTrue(failedCost.chargedSteps()>0 && failedCost.chargedSteps()<=500,"the real 5000-step timeline reaches its 500-step quota");
            assertEquals(1,failedCost.executions());
            assertTrue(mixedResults.get(0).frame().variables().isEmpty(),"the failed program publishes no partial variable writes");
            assertFalse(mixedResults.get(0).frame().variables().containsKey("n"));
            assertTrue(mixedResults.get(0).frame().effects().isEmpty());
            assertTrue(mixedResults.get(0).remainingSteps()>0 && mixedResults.get(0).remainingSteps()<500,"the primary retains frame-level reserve; it is not an exception path");
            assertTrue(mixedResults.get(1).succeeded());
            assertEquals(1.0, mixedResults.get(1).frame().variables().get("step_count"), 0.0);
            assertTrue(isolatedAfterPoolCost>0,"the healthy sibling really ran on a pooled thread");
            var healthyCost=healthy.lastCost();
            assertTrue(healthyCost.totalChargedSteps()>0,"the healthy sibling really ran");
            assertFalse(healthyCost.degraded(),"healthy sibling must never inherit the primary's failed debit");
            assertEquals(4_000_000L,mixed.get(1).maxSteps(),"sibling retains its own full frame allowance");
            // The unmodified dance still runs on a newly created healthy owner with a large independent budget.
            var nextFrame=healthy.evaluate(1,STEP_NS,inputs,new ScriptBudget(4_000_000,128,new CancellationToken()));
            assertTrue(nextFrame.variables().get("step_count")>0.0);
            assertTrue(nextFrame.variables().containsKey("scaled"));
            assertArrayEquals(mixedResults.get(1).frame().pose().rotations(),nextFrame.pose().rotations(),0.0f);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertPoseBitIdentical(CodedPoseFrame expected, CodedPoseFrame actual, int entity, int frame) {
        assertEquals(expected.step(), actual.step());
        assertEquals(expected.variables().keySet(), actual.variables().keySet());
        for (var entry : expected.variables().entrySet()) {
            assertEquals(
                    Double.doubleToRawLongBits(entry.getValue()),
                    Double.doubleToRawLongBits(actual.variables().get(entry.getKey())),
                    "var '" + entry.getKey() + "' bit mismatch entity=" + entity + " frame=" + frame);
        }
        assertFloatArrayBitsEqual(expected.pose().rotations(), actual.pose().rotations());
        assertFloatArrayBitsEqual(expected.pose().translations(), actual.pose().translations());
        assertFloatArrayBitsEqual(expected.pose().scales(), actual.pose().scales());
    }

    private static void assertFloatArrayBitsEqual(float[] expected, float[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]), "index " + i);
        }
    }
}
