package dev.spm.core.scene.program;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.spm.core.scene.CodedLoopMode;
import dev.spm.core.scene.program.ProgramControllerInput.BlendWeight;
import dev.spm.core.scene.program.ProgramControllerInput.StateInput;
import dev.spm.core.scene.program.ProgramControllerInput.Transition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Migrated from the host {@code AnimationProgramTest}: the same acceptance and rejection decisions,
 * expressed against the kernel input model instead of host asset types.
 */
final class AnimationProgramAnalyzerTest {

    private static final String CONTROLLER = "controller";

    private record Fixture(ProgramModelInput model, String resource) {
        AnimationProgramAnalyzer.Result bind() {
            return AnimationProgramAnalyzer.bind(model, "test");
        }

        AnimationProgramAnalyzer.Result bind(String modelId, ProgramLogger logger) {
            return AnimationProgramAnalyzer.bind(model, modelId, logger);
        }
    }

    /**
     * One clip with a timeline statement and six keyframe expressions (three channels, two
     * keyframes each), activated by a single unconditional controller state.
     */
    private static Fixture fixture(String clipName, String variable, String script, String... consumers) {
        ProgramModelInput.Builder builder = new ProgramModelInput.Builder();
        List<String> allExpressions = new ArrayList<>();
        List<String> poseExpressions = new ArrayList<>();
        for (int channel = 0; channel < 3; channel++) {
            allExpressions.add("v." + variable);
            poseExpressions.add("v." + variable);
            allExpressions.add("v." + variable + "+720");
            poseExpressions.add("v." + variable + "+720");
        }
        allExpressions.add(script);
        builder.clip(new ProgramClipInput("main/" + clipName, clipName, .023, CodedLoopMode.LOOP, false,
                false, false, List.of(script), allExpressions, poseExpressions));
        for (int index = 0; index < consumers.length; index++) {
            String name = "other" + index;
            builder.clip(new ProgramClipInput("main/" + name, name, .023, CodedLoopMode.LOOP, false,
                    false, false, List.of(consumers[index]), List.of(consumers[index]), List.of()));
        }
        builder.controller(new ProgramControllerInput(CONTROLLER, "default",
                List.of(new StateInput("default", List.of(), List.of(),
                        List.of(new BlendWeight(clipName, null)), List.of(), List.of(clipName)))));
        return new Fixture(builder.build(), "main/" + clipName);
    }

    private static Fixture simple() {
        return fixture("arbitrary", "motion", "v.motion=ysm.second_order('spring',math.sin(q.life_time*40),2,0.5,1);");
    }

    @Test
    void propertyAfterCallPreservesOwnerDependencies() {
        var facts = AnimationProgramAnalyzer.inspect("v.x=q.position(v.axis).x + .25;");
        assertTrue(facts.reasons().stream().noneMatch(r -> r.contains("parse failure")), facts::toString);
        assertTrue(facts.reads().contains("axis"));
        assertTrue(AnimationProgramAnalyzer.inspect("v.x=q.position(0).;").unknownEffect());
    }

    @Test
    void parseFailureIsNotAValidZeroAndSyntaxIsRejected() {
        assertTrue(AnimationProgramAnalyzer.inspect("0").reasons().isEmpty());
        assertFalse(AnimationProgramAnalyzer.inspect("v.x=(").reasons().isEmpty());
        assertTrue(AnimationProgramAnalyzer.inspect("v.x=(").unknownEffect());
        assertFalse(AnimationProgramAnalyzer.inspect("v.x=unknown.effect(1)").reasons().isEmpty());
        assertTrue(AnimationProgramAnalyzer.inspect((String) null).unknownEffect());
    }

    @Test
    void symbolsRetainOriginalNamespacesAndBindingIdentity() {
        var facts = AnimationProgramAnalyzer.inspect("variable.private_name=ysm.first_order('spring',q.life_time);");
        assertEquals(Set.of("private_name"), facts.writes());
        assertEquals(Set.of("first:spring"), facts.physicsNodes());
        assertTrue(facts.reasons().isEmpty());
        assertEquals(Set.of("life_time"), facts.times().keySet());
    }

    @Test
    void automaticPlanIgnoresModelAnimationBoneAndPrivateVariableNames() {
        for (String name : List.of("first", "renamed")) {
            var fixture = fixture(name, name, "variable." + name + "=ysm.first_order('node',math.sin(q.life_time*30),4);");
            var result = fixture.bind();
            var diagnostic = result.diagnostics().get(0);
            assertTrue(diagnostic.accepted(), diagnostic::toString);
            var plan = result.plans().get(fixture.resource());
            assertNotNull(plan);
            assertEquals(.023, plan.period(), 0.0);
            assertEquals(6, plan.poseExpressions().size());
            assertEquals(1, fixture.model().clips().get(0).timelineStatements().size(),
                    "analysis must not erase the event timeline");
            assertThrows(UnsupportedOperationException.class, () -> plan.statements().clear());
            assertEquals(1, result.acceptedCount());
        }
    }

    @Test
    void failedUnknownMixedAndConflictingProgramsAreRejected() {
        assertFalse(fixture("parse", "motion", "v.motion=ysm.second_order('spring',unknown.x);")
                .bind().diagnostics().get(0).accepted());
        assertFalse(fixture("unknown", "motion", "v.motion=ysm.second_order('spring',math.random(0,1));")
                .bind().diagnostics().get(0).accepted());
        assertFalse(fixture("conflict", "motion", "v.motion=ysm.second_order('spring',1);", "v.motion=2;")
                .bind().diagnostics().get(0).accepted());
        assertFalse(fixture("shared", "motion", "v.motion=ysm.first_order('same',1);", "v.x=ysm.first_order('same',2);")
                .bind().diagnostics().get(0).accepted());
        assertFalse(fixture("dynamic", "motion", "v.motion=ysm.first_order(v.motion,1);")
                .bind().diagnostics().get(0).accepted());

        ProgramModelInput.Builder mixed = new ProgramModelInput.Builder()
                .clip(new ProgramClipInput("main/mixed", "mixed", .023, CodedLoopMode.LOOP, false, false, true,
                        List.of("v.motion=1;"), List.of("v.motion=1;"), List.of()))
                .controller(new ProgramControllerInput(CONTROLLER, "default",
                        List.of(new StateInput("default", List.of(), List.of(),
                                List.of(new BlendWeight("mixed", null)), List.of(), List.of("mixed")))));
        assertFalse(AnimationProgramAnalyzer.bind(mixed.build(), "test").diagnostics().get(0).accepted());
    }

    @Test
    void controllerFeedbackHistoryAndConditionalPersistenceAreRejected() {
        var fixture = simple();
        var model = fixture.model();
        var replacement = new ProgramControllerInput(CONTROLLER, "default",
                List.of(new StateInput("default", List.of(), List.of(),
                        List.of(new BlendWeight("arbitrary", "v.motion")), List.of(), List.of("arbitrary"))));
        var withFeedback = new ProgramModelInput(model.clips(), List.of(replacement), model.functions(),
                model.externalControls());
        assertFalse(AnimationProgramAnalyzer.bind(withFeedback, "test").diagnostics().get(0).accepted());

        assertFalse(fixture("history", "motion",
                "v.motion=ysm.first_order('spring',v.previous);v.previous=q.life_time;")
                .bind().diagnostics().get(0).accepted());
        assertFalse(fixture("conditional", "motion", "q.is_on_ground ? {v.motion=ysm.first_order('spring',1);};")
                .bind().diagnostics().get(0).accepted());
    }

    @Test
    void analysisNeverExecutesAFunction() {
        var facts = AnimationProgramAnalyzer.inspect("v.x=custom.side_effect();");
        assertTrue(facts.unknownEffect());
        assertTrue(AnimationProgramAnalyzer.inspect("v.x=function.left(1);").unknownEffect());
    }

    @Test
    void guiWriterAndUnserviceablePeriodPreventTakeover() {
        var fixture = simple();
        var diagnostics = AnimationProgramAnalyzer.bind(
                new ProgramModelInput(fixture.model().clips(), fixture.model().controllers(),
                        Map.of(), List.of("v.motion=0")),
                "ui");
        assertFalse(diagnostics.diagnostics().get(0).accepted());

        ProgramModelInput fast = new ProgramModelInput(List.of(new ProgramClipInput("main/fast", "fast", .001,
                CodedLoopMode.LOOP, false, false, false, List.of("v.motion=ysm.first_order('spring',1);"),
                List.of("v.motion=ysm.first_order('spring',1);"), List.of())),
                fixture.model().controllers(), Map.of(), List.of());
        assertTrue(AnimationProgramAnalyzer.bind(fast, "ui").diagnostics().get(0).reasons()
                .contains("period exceeds the eight-step client-tick budget"));

        ProgramModelInput slow = new ProgramModelInput(List.of(new ProgramClipInput("main/slow", "slow", .5,
                CodedLoopMode.LOOP, false, false, false, List.of("v.motion=ysm.first_order('spring',1);"),
                List.of("v.motion=ysm.first_order('spring',1);"), List.of())),
                fixture.model().controllers(), Map.of(), List.of());
        assertFalse(AnimationProgramAnalyzer.bind(slow, "ui").diagnostics().get(0).accepted());
        assertTrue(AnimationProgramAnalyzer.bind(slow, "ui").diagnostics().get(0).reasons()
                .contains("physics period exceeds the existing solver recovery window"));
    }

    @Test
    void knownEntityInputIsRecordedButUnknownBindingIsNotTrusted() {
        var fixture = fixture("input", "motion", "v.motion=ysm.first_order('node',q.is_on_ground,2);");
        var result = fixture.bind();
        assertTrue(result.diagnostics().get(0).accepted(), () -> result.diagnostics().toString());
        assertEquals(Set.of("is_on_ground"),
                new HashSet<>(result.plans().get(fixture.resource()).inputs().values()));
        assertFalse(AnimationProgramAnalyzer.inspect("v.x=injected.life_time").reasons().isEmpty());
        assertFalse(AnimationProgramAnalyzer.inspect("v.x=q.made_up_query").reasons().isEmpty());
    }

    @Test
    void readOnlyBoneConsumerInAnotherClipNeedsAProvenPhase() {
        var fixture = simple();
        assertTrue(fixture.bind().diagnostics().get(0).accepted());
        var model = fixture.model();
        var reader = new ProgramClipInput("other/reader", "reader", .023, CodedLoopMode.LOOP, false,
                false, false, List.of(), List.of("v.motion", "v.motion"), List.of("v.motion", "v.motion"));
        var withReader = new ProgramModelInput(
                List.of(model.clips().get(0), reader), model.controllers(), Map.of(), List.of());
        var diagnostics = AnimationProgramAnalyzer.bind(withReader, "phase").diagnostics();
        assertFalse(diagnostics.get(0).accepted());
        assertTrue(diagnostics.get(0).reasons().stream().anyMatch(reason -> reason.contains("consumer phase outside")),
                diagnostics.get(0).reasons()::toString);
    }

    @Test
    void definiteOverwritesProvesAWholeStepOverwrite() {
        assertTrue(AnimationProgramAnalyzer.definiteOverwrites("v.a=1;", Set.of("a")).isEmpty());
        assertTrue(AnimationProgramAnalyzer.definiteOverwrites("v.a=1;v.a=v.a+1;", Set.of("a")).isEmpty(),
                "a write that dominates the step makes the later read provable");
        assertTrue(AnimationProgramAnalyzer.definiteOverwrites("v.a=v.a+1;", Set.of("a"))
                .contains("unverified history/accumulator recovery: a"));
        assertTrue(AnimationProgramAnalyzer.definiteOverwrites("q.is_on_ground ? {v.a=1;};", Set.of("a"))
                .contains("outputs not overwritten on every step"));
        assertTrue(AnimationProgramAnalyzer.definiteOverwrites("v.b=1;", Set.of("a"))
                .contains("outputs not overwritten on every step"));
    }

    @Test
    void stableAttachmentClipsAndClipsWithoutTimelineAreNotAnalyzed() {
        var stable = new ProgramModelInput(List.of(
                new ProgramClipInput("main/stable", "stable", .023, CodedLoopMode.LOOP, true, false, false,
                        List.of("v.motion=1;"), List.of("v.motion=1;"), List.of()),
                new ProgramClipInput("main/quiet", "quiet", .023, CodedLoopMode.LOOP, false, false, false,
                        List.of(), List.of("v.motion"), List.of("v.motion"))),
                List.of(), Map.of(), List.of());
        var result = AnimationProgramAnalyzer.bind(stable, "skip");
        assertTrue(result.diagnostics().isEmpty());
        assertTrue(result.plans().isEmpty());
        assertEquals(0, result.acceptedCount());
    }

    @Test
    void diagnosticsQuoteTheResourceAndLogThroughTheAdapter() {
        var fixture = simple();
        List<String> messages = new ArrayList<>();
        var result = fixture.bind("model-id", (format, arguments) -> messages.add(format + " " + List.of(arguments)));
        assertEquals(1, result.diagnostics().size());
        assertEquals("main/arbitrary", result.diagnostics().get(0).resource());
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("[SM-PROGRAM]"), messages.get(0));
        assertTrue(messages.get(0).contains("model-id"), messages.get(0));
    }

    @Test
    void transitionConditionsAreSitesEvenWhenTheStateIsRejected() {
        var fixture = simple();
        var model = fixture.model();
        var state = model.controllers().get(0).states().get(0);
        var withTransition = new StateInput(state.name(), state.onEntry(), state.onExit(), state.blendWeights(),
                List.of(new Transition("other", "v.motion>0")), state.referencedClips());
        var replaced = new ProgramModelInput(model.clips(),
                List.of(new ProgramControllerInput(CONTROLLER, "default", List.of(withTransition))),
                Map.of(), List.of());
        var diagnostic = AnimationProgramAnalyzer.bind(replaced, "transition").diagnostics().get(0);
        assertFalse(diagnostic.accepted(), "a transition makes activation conditional");
        assertTrue(diagnostic.reasons().contains("activation/phase is not a single unconditional controller state"));
    }

    @Test
    void analysisCollectsScopedCallsWithoutLosingDependencies() {
        String source = "v.x=q.position(0).x + q.outer(q.inner('key',2),v.axis) + q.position(0);";
        var result = AnimationProgramAnalyzer.analyze(source);
        assertEquals(AnimationProgramAnalyzer.inspect(source), result.facts());
        assertTrue(result.facts().reads().contains("axis"), result::toString);
        var calls = result.literalCalls("A");
        assertEquals(2, calls.size());
        assertEquals("query.position", calls.get(0).name());
        assertEquals("query.inner", calls.get(1).name());
        assertEquals(java.util.List.of(dev.spm.core.scene.MolangValue.text("key"),
                dev.spm.core.scene.MolangValue.number(2)), calls.get(1).arguments());
        assertEquals("A", calls.get(0).controllerScope());
        assertEquals("B", result.literalCalls("B").get(0).controllerScope());
        assertTrue(AnimationProgramAnalyzer.analyze("q.position(0).;").calls().isEmpty());
        assertTrue(AnimationProgramAnalyzer.analyze("ysm.first_order('x',1)").calls().isEmpty());
    }

    @Test
    void explicitPositionsAndPrecompiledScriptsSurviveBinding() {
        var binding = new AnimationProgramAnalyzer.Binding();
        var program = dev.spm.core.scene.MolangProgram.compile("v.x=1;");
        binding.register("ok", "v.x=1;", program, null, false, 0);
        binding.register("failed", "v.x=1;", null, "injected", false, 0);
        var summary = binding.summary("ok");
        assertTrue(binding.summary("failed").facts().unknownEffect());
        var model = fixture("motion", "x", "ok").model();
        binding.timeline(model.clips().get(0), 6, 7);
        var result = AnimationProgramAnalyzer.bind(model, "model", ProgramLogger.noop(), binding);
        assertEquals(1, result.acceptedCount(), result::toString);
        org.junit.jupiter.api.Assertions.assertSame(program, result.plans().get("main/motion").statements().get(0));
        org.junit.jupiter.api.Assertions.assertSame(summary, binding.summary("ok"));
        var duplicate = new ProgramClipInput("main/motion", "motion", .05, CodedLoopMode.LOOP,
                false, false, false, List.of("ok"), List.of("ok", "ok", "ok"), List.of());
        binding.timeline(duplicate, 1, 2);
        var rejected = AnimationProgramAnalyzer.bind(new ProgramModelInput(List.of(duplicate),
                model.controllers(), Map.of(), List.of()), "model", ProgramLogger.noop(), binding);
        var reasons = rejected.diagnostics().get(0).reasons().toString();
        assertTrue(reasons.contains("expression/0") && reasons.contains("expression/2"), reasons);
        assertFalse(reasons.contains("expression/1"), reasons);
    }

    @Test
    void statementProofComposesInTimelineOrderWithoutLeakingBetweenClips() {
        var binding = new AnimationProgramAnalyzer.Binding();
        var controllers = fixture("motion", "x", "v.x=1;").model().controllers();
        var lines = List.of("v.x=1;", "v.x=v.x+1;");
        for (boolean reversed : List.of(false, true, false)) {
            var ordered = reversed ? List.of(lines.get(1), lines.get(0)) : lines;
            var clip = new ProgramClipInput("main/motion", "motion", .05, CodedLoopMode.LOOP,
                    false, false, false, ordered, ordered, List.of());
            var model = new ProgramModelInput(List.of(clip), controllers, Map.of(), List.of());
            var diagnostic = AnimationProgramAnalyzer.bind(model, "test", ProgramLogger.noop(), binding)
                    .diagnostics().get(0);
            assertEquals(!reversed, diagnostic.accepted(), diagnostic::toString);
            if (reversed) assertTrue(diagnostic.reasons().contains("unverified history/accumulator recovery: x"));
        }
    }

    @Test
    void shortCircuitWritesDoNotDominateFollowingReads() {
        var failures = AnimationProgramAnalyzer.definiteOverwrites(
                "q.is_on_ground && (v.x=1);v.y=v.x;v.x=2;", Set.of("x", "y"));
        assertEquals(List.of("unverified history/accumulator recovery: x"), failures);
        assertTrue(AnimationProgramAnalyzer.definiteOverwrites(
                "(v.x=1)+(v.y=v.x);", Set.of("x", "y")).isEmpty());
    }
}
