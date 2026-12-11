package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.Skeleton;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.budget;
import static dev.spm.core.scene.PoseControllerTest.library;
import static dev.spm.core.scene.PoseControllerTest.obj;
import static org.junit.jupiter.api.Assertions.*;

class PreanalysisAndDedupTest {
    private static final long STEP_NS = 16_666_667L;

    @AfterEach
    void restoreTimelineBudget() {
        TimelineBudget.reset();
    }

    @Test
    void multiSlotSameStepTimelineDeduplicatesAcrossCodedAndJsonSlotsWhileKeepingIndependentSampling() {
        TimelineBudget.instructionsPerStep(0);
        List<String> heavyStatements = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            heavyStatements.add("v.acc = (v.acc ?? 0) + 1;");
        }
        var doc = new ModelDocument("test", "ysm-raw-v2",
                new Skeleton(List.of("root"), new int[]{-1}, new float[]{0, 0, 0}),
                List.of(), BonePose.identity(1), List.of(), List.of(),
                obj("animations", obj(
                        "ribbon_script", obj(
                                "loop", true,
                                "animation_length", 0.01,
                                "timeline", obj("0", heavyStatements),
                                "sound_effects", obj("0", "test.tick"),
                                "bones", obj("root", obj("rotation", List.of(0, 0, 15)))))));
        var lib = PoseAnimationLibrary.fromModel(doc, budget());
        var jsonCtrl = PoseControllerDefinition.decode(obj("animation_controllers",
                obj("c_json", obj("states", obj("default",
                        obj("animations", List.of("ribbon_script", "ribbon_script")))))),
                "c_json", lib, budget());

        // Single slot baseline
        var singleOwner = new CodedAnimationCollection(lib, BonePose.identity(1),
                List.of(CodedControllerDefinition.hostDriven("s0", 0, false)), 60, 42);
        var singleCmd = Map.of("s0", CodedControllerCommand.play("ribbon_script", CodedLoopMode.LOOP, 0, 1.0));
        var singleInputs = new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), singleCmd);
        var singleBudget = new ScriptBudget(1_000_000, 128, new CancellationToken());
        CodedPoseFrame singleLast = null;
        for (int f = 0; f < 10; f++) {
            singleLast = singleOwner.evaluate(f, f * STEP_NS, singleInputs, singleBudget);
        }
        long singleStepsUsed = 1_000_000 - singleBudget.remainingSteps();

        // 5 slots: 1 JSON slot listing ribbon_script twice + 4 coded slots (2 additive)
        var multiDefs = List.of(
                CodedControllerDefinition.hostDriven("json_slot", 0, false, jsonCtrl),
                CodedControllerDefinition.hostDriven("s1", 0, true),
                CodedControllerDefinition.hostDriven("s2", 0, true),
                CodedControllerDefinition.hostDriven("s3", 0, false),
                CodedControllerDefinition.hostDriven("s4", 0, false));
        var multiOwner = new CodedAnimationCollection(lib, BonePose.identity(1), multiDefs, 60, 42);
        var multiCmds = Map.of(
                "s1", CodedControllerCommand.play("ribbon_script", CodedLoopMode.LOOP, 0, 1.0),
                "s2", CodedControllerCommand.play("ribbon_script", CodedLoopMode.LOOP, 0, 1.0),
                "s3", CodedControllerCommand.play("ribbon_script", CodedLoopMode.LOOP, 0, 1.0),
                "s4", CodedControllerCommand.play("ribbon_script", CodedLoopMode.LOOP, 0, 1.0));
        var multiInputs = new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), multiCmds);
        var multiBudget = new ScriptBudget(1_000_000, 128, new CancellationToken());
        CodedPoseFrame multiLast = null;
        for (int f = 0; f < 10; f++) {
            multiLast = multiOwner.evaluate(f, f * STEP_NS, multiInputs, multiBudget);
        }
        long multiStepsUsed = 1_000_000 - multiBudget.remainingSteps();

        // Exactly 10 steps * 20 statements = 200 regardless of 6 concurrent listings across 5 slots!
        assertEquals(200.0, singleLast.variables().get("acc"), 1e-9);
        assertEquals(200.0, multiLast.variables().get("acc"), 1e-9);
        // Sound effect fires once per step, not 6x per step!
        assertEquals(1, singleLast.effects().size());
        assertEquals(1, multiLast.effects().size());
        // Budget cost did NOT scale 6x with duplicate slots (should stay well under 2x single slot).
        assertTrue(multiStepsUsed < singleStepsUsed * 2,
                "Expected deduped multi-slot budget (" + multiStepsUsed + ") < 2x single (" + singleStepsUsed + ")");
        // Bone sampling remains independent per slot (s4 overwrites to 15 deg).
        assertEquals(Math.toRadians(15.0), multiLast.pose().rotations()[2], 1e-5);
    }

    @Test
    void pausedEarlierSlotDoesNotSuppressActiveLaterSlotTimeline() {
        var lib = library(obj("a", obj(
                "loop", true,
                "animation_length", 1.0,
                "timeline", obj("0.01", "v.fired = (v.fired ?? 0) + 1;"))));
        var defs = List.of(
                CodedControllerDefinition.hostDriven("paused_slot", 0, false),
                CodedControllerDefinition.hostDriven("active_slot", 0, false));
        var owner = new CodedAnimationCollection(lib, BonePose.identity(1), defs, 60, 42);
        var cmds = Map.of(
                "paused_slot", new CodedControllerCommand(CodedPlayDecision.PAUSE, "a", CodedLoopMode.LOOP, 0, 1.0, false, false),
                "active_slot", CodedControllerCommand.play("a", CodedLoopMode.LOOP, 0, 1.0));
        var inputs = new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), cmds);
        owner.evaluate(0, 0, inputs, budget());
        var f1 = owner.evaluate(1, STEP_NS, inputs, budget());
        assertEquals(1.0, f1.variables().get("fired"), 1e-9);
    }

    @Test
    void twoSlotsAtDifferentOffsetsStillFireDistinctEventsOnSameStep() {
        var lib = library(obj("walk", obj(
                "loop", true,
                "animation_length", 1.0,
                "timeline", obj("0.01", "v.e1 = (v.e1 ?? 0) + 1;", "0.03", "v.e2 = (v.e2 ?? 0) + 1;"))));
        var defs = List.of(
                CodedControllerDefinition.hostDriven("s0", 0, false),
                CodedControllerDefinition.hostDriven("s1", 0, false));
        var owner = new CodedAnimationCollection(lib, BonePose.identity(1), defs, 60, 42);
        // Start s0 on step 0, start s1 on step 1 (so on step 2, s0 is at 2/60=0.033s hitting 0.03 while s1 is at 1/60=0.0167s hitting 0.01!)
        var cmd0 = Map.of("s0", CodedControllerCommand.play("walk", CodedLoopMode.LOOP, 0, 1.0));
        var cmdBoth = Map.of(
                "s0", CodedControllerCommand.play("walk", CodedLoopMode.LOOP, 0, 1.0),
                "s1", CodedControllerCommand.play("walk", CodedLoopMode.LOOP, 0, 1.0));
        owner.evaluate(0, 0, new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), cmd0), budget());
        owner.evaluate(1, STEP_NS, new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), cmdBoth), budget());
        var f2 = owner.evaluate(2, 2 * STEP_NS, new SceneInputs(Map.of(), MolangBindings.empty(), true, SceneInputs.SyncMode.HOST, Map.of(), cmdBoth), budget());
        // e1 fired on step 1 (for s0) AND step 2 (for s1) -> 2; e2 fired on step 2 (for s0) -> 1.
        assertEquals(2.0, f2.variables().get("e1"), 1e-9);
        assertEquals(1.0, f2.variables().get("e2"), 1e-9);
    }

    @Test
    void preanalysisBundlePrecompilesLayoutTemplateHostCallsAndMatchesDirectConstructionBitForBit() {
        var skeleton = new Skeleton(List.of("root", "arm"), new int[]{-1, 0}, new float[]{0, 0, 0, 0, 1, 0});
        var bind = BonePose.identity(2);
        var doc = new ModelDocument("bundle_test", "ysm-raw-v2", skeleton, List.of(), bind, List.of(), List.of(),
                obj("animations", obj(
                        "idle", obj(
                                "loop", true,
                                "animation_length", 1.0,
                                "timeline", obj("0", List.of(
                                        "v.alpha = q.is_item_name_any('slot.weapon.mainhand', 'minecraft:bow') ? 2 : 1;",
                                        "v.beta = fn.double_val(v.alpha);")),
                                "bones", obj(
                                        "arm", obj("rotation", List.of("v.beta * 10", 0, 0)))))));
        var lib = PoseAnimationLibrary.fromModel(doc, budget());
        var ctrl = PoseControllerDefinition.decode(obj("animation_controllers",
                obj("main_ctrl", obj("states", obj("default",
                        obj("on_entry", List.of("v.entered = 1;"),
                                "animations", List.of("idle")))))),
                "main_ctrl", lib, budget());
        var codedDefs = List.of(CodedControllerDefinition.hostDriven("main_ctrl", 0, false, ctrl));
        var functions = Map.of("double_val", MolangProgram.compile("return args[0] * 2;"));
        var hooks = new MolangHooks(
                List.of(MolangProgram.compile("v.init_flag = 1;")),
                List.of(), List.of(), List.of(), List.of(), List.of());

        PreanalysisBundle.Cache cache = new PreanalysisBundle.Cache(8);
        PreanalysisBundle bundle = cache.getOrCompute("sha256:model-v1", () ->
                PreanalysisBundle.compile("sha256:model-v1", skeleton, bind, lib,
                        Map.of("main_ctrl", ctrl), codedDefs, functions, hooks));
        assertSame(bundle, cache.get("sha256:model-v1"));
        assertTrue(bundle.isParallelSafe());
        assertTrue(bundle.inventory().variableNames().containsAll(List.of("alpha", "beta", "entered", "init_flag")));
        assertTrue(bundle.literalHostCalls().stream().anyMatch(c -> c.name().equals("query.is_item_name_any")));

        // Verify parity against direct construction using bundle's scoped literal host calls
        Map<MolangBindings.Call, MolangValue> callMap = new java.util.LinkedHashMap<>();
        for (MolangBindings.Call call : bundle.inventory().literalHostCallsForScope("main_ctrl")) {
            callMap.put(call, MolangValue.bool(true));
        }
        var bindings = new MolangBindings(Map.of(), callMap);
        var inputs = new SceneInputs(Map.of(), bindings);

        var directOwner = new CodedAnimationCollection(lib, bind, codedDefs, 12, 99, functions, hooks, new MolangVariableScope());
        var bundledOwner = bundle.createCodedCollection(12, 99, bundle.createVariableScope());

        for (int f = 0; f < 5; f++) {
            var directFrame = directOwner.evaluate(f, f * STEP_NS, inputs, budget());
            var bundledFrame = bundledOwner.evaluate(f, f * STEP_NS, inputs, budget());
            assertArrayEquals(directFrame.pose().rotations(), bundledFrame.pose().rotations());
            assertArrayEquals(directFrame.pose().translations(), bundledFrame.pose().translations());
            assertArrayEquals(directFrame.pose().scales(), bundledFrame.pose().scales());
            assertEquals(directFrame.variables(), bundledFrame.variables());
        }
        // Verify 100 entity instantiations reuse the cached bundle cheaply and keep isolated scopes.
        long startNs = System.nanoTime();
        List<CodedAnimationCollection> entities = new ArrayList<>(100);
        for (int i = 0; i < 100; i++) {
            entities.add(bundle.createCodedCollection(12, 100 + i, bundle.createVariableScope()));
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertEquals(100, entities.size());
        assertTrue(elapsedMs < 500, "100 entity instantiations should be fast, took " + elapsedMs + "ms");
    }

    @Test
    void parallelSafetyAnalyzerFlagsDynamicHostCallsAndAcceptsPurePrograms() {
        var pure = MolangProgram.compile("v.x = math.sin(q.anim_time * 90) + ysm.first_order('s', q.ground_speed, 0.2); return v.x;");
        var pureReport = ParallelSafetyAnalyzer.analyze(pure);
        assertTrue(pureReport.parallelSafe());
        assertTrue(pureReport.usesPhysicsFilters());
        assertTrue(pureReport.referencedVariables().contains("x"));

        var literalCall = MolangProgram.compile("q.is_item_name_any('slot.weapon.mainhand', 'minecraft:bow') ? 1 : 0");
        var literalReport = ParallelSafetyAnalyzer.analyze(literalCall);
        assertTrue(literalReport.parallelSafe());
        assertEquals(1, literalReport.literalHostCalls().size());

        var dynamicCall = MolangProgram.compile("q.is_item_name_any(v.slot_name, 'minecraft:bow') ? 1 : 0");
        var dynamicReport = ParallelSafetyAnalyzer.analyze(dynamicCall);
        assertFalse(dynamicReport.parallelSafe());
        assertTrue(dynamicReport.dynamicHostCalls().contains("query.is_item_name_any"));
        assertTrue(dynamicReport.reasons().contains("dynamic_host_call:query.is_item_name_any"));
    }
}
