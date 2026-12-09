package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Timeline script cost policy on the production slot path (a JSON controller state playing a clip,
 * i.e. {@link LayeredPoseExecution} → {@link PoseClipTimeline#append}).
 *
 * <p>A YSM ribbon/cloth simulation is a looping clip shorter than one 60 Hz step whose whole
 * instruction list sits at {@code t = 0} (reference packs use {@code animation_length = 0.01}). Two
 * things are pinned here:</p>
 * <ol>
 *   <li>a window covering more than one of those cycles runs the script <b>once</b> — the state update
 *       is a simulation step, not an authored event, so integrating it twice inside one step is wrong
 *       and is exactly what made 火花 v1.0 pay 1.67 passes per step;</li>
 *   <li>a script above {@link TimelineBudget#instructionsPerStep()} is spread over several steps and
 *       the skipped cycles are dropped, never replayed.</li>
 * </ol>
 * <p>A clip at least one step long keeps the full per-step dispatch: dropping a cycle there would drop
 * authored sounds and particles.</p>
 */
class TimelineBudgetTest {
    private static final long STEP = 16_666_667L;
    private static final int INSTRUCTIONS = 40;

    @AfterEach void restore() { TimelineBudget.reset(); }

    /** {@value #INSTRUCTIONS} separate timeline statements, each bumping {@code v.count}. */
    private static List<String> instructions() {
        List<String> list = new ArrayList<>();
        for (int i = 0; i < INSTRUCTIONS; i++) list.add("v.count=v.count+1;");
        return list;
    }

    private static PoseAnimationLibrary scriptLibrary(double length) {
        return library(obj("script", obj("loop", true, "animation_length", length,
                "timeline", obj("0", instructions()))));
    }

    /** The production shape: a JSON controller whose only state plays the clip at full weight. */
    private static CodedControllerDefinition slot(PoseAnimationLibrary library) {
        var graph = PoseControllerDefinition.decode(obj("animation_controllers",
                        obj("controller.test", obj("states", obj("default", obj("animations", List.of("script")))))),
                "controller.test", library, budget());
        return CodedControllerDefinition.hostDriven("main", 0.0, false, graph);
    }

    private static double passes(PoseAnimationLibrary library, int frames) {
        var owner = new CodedAnimationCollection(library, BonePose.identity(1),
                List.of(slot(library)), 60, 42);
        double count = 0;
        for (int i = 0; i < frames; i++) {
            var frame = owner.evaluate(i, i * STEP, new SceneInputs(Map.of()), budget());
            Object value = frame.variables().get("count");
            count = value instanceof Number number ? number.doubleValue() : 0.0;
        }
        return count / INSTRUCTIONS;
    }

    @Test void aSubStepScriptRunsOncePerStepNotOncePerCoveredCycle() {
        TimelineBudget.instructionsPerStep(0);
        assertEquals(1, TimelineBudget.divisorFor(INSTRUCTIONS));
        // 60 steps of 1/60 s span 100 cycles of a 0.01 s loop: 1.67 passes per step without the
        // collapse, exactly one with it.
        assertEquals(60, passes(scriptLibrary(0.01), 60), 0.001);
    }

    @Test void aHeavyScriptIsSpreadOverSeveralStepsAndSkippedCyclesAreNotReplayed() {
        TimelineBudget.instructionsPerStep(14);
        assertEquals(3, TimelineBudget.divisorFor(INSTRUCTIONS));
        double executed = passes(scriptLibrary(0.01), 60);
        assertTrue(executed >= 18 && executed <= 22,
                "one pass every 3rd step of 60: expected ~20, got " + executed);
    }

    @Test void aClipAtLeastOneStepLongIsNeverRateLimited() {
        // 0.1 s loop: one authored pass every 6th step, 10 in 60 steps. The budget below would ask
        // for a divisor of 3, and a clip this long must ignore it.
        TimelineBudget.instructionsPerStep(14);
        assertEquals(3, TimelineBudget.divisorFor(INSTRUCTIONS));
        assertEquals(10, passes(scriptLibrary(0.1), 60), 0.001);
    }

    @Test void theDefaultBudgetSpreadsTheMeasuredHeavyScript() {
        assertEquals(3, TimelineBudget.divisorFor(10_938));
        assertEquals(1, TimelineBudget.divisorFor(TimelineBudget.DEFAULT_INSTRUCTIONS_PER_STEP));
        assertEquals(TimelineBudget.MAX_DIVISOR, TimelineBudget.divisorFor(Integer.MAX_VALUE / 2));
        TimelineBudget.instructionsPerStep(0);
        assertEquals(1, TimelineBudget.divisorFor(1_000_000));
    }
}
