package dev.spm.core.scene;

import dev.spm.core.api.ModelDocument.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A {@code blend_transitions} point curve is the authored form of YSM's segmented beginning
 * transition: times are seconds, values are the outgoing state's weight, and the entering weight is
 * one minus that value. These tests pin the curve to the scalar {@code blend_transition} it
 * generalises, and to the tick-level behavior of the original runtime (the transition length is the
 * last authored point, and the entering state is fully weighted from there on).
 */
class BlendCurveTransitionTest {
    private static final long STEP_NANOS = 16_666_667L;

    private static PoseAnimationLibrary library() {
        return PoseControllerTest.library(PoseControllerTest.obj(
                "a", PoseControllerTest.obj("animation_length", 1, "loop", true,
                        "bones", PoseControllerTest.obj("root", PoseControllerTest.obj("position", List.of(16, 0, 0)))),
                "b", PoseControllerTest.obj("animation_length", 1, "loop", true,
                        "bones", PoseControllerTest.obj("root", PoseControllerTest.obj("position", List.of(0, 16, 0))))));
    }

    private static JsonObject curve(Object... timesAndWeights) {
        Map<String, JsonValue> points = new LinkedHashMap<>();
        for (int index = 0; index < timesAndWeights.length; index += 2) {
            points.put((String) timesAndWeights[index], new JsonNumber(((Number) timesAndWeights[index + 1]).doubleValue()));
        }
        return new JsonObject(points);
    }

    /** Runs default(a) -> next(b) at step 1 and returns the controller positioned in {@code next}. */
    private static PoseAnimationController enterNext(JsonObject defaultState, JsonObject nextState) {
        Map<String, JsonValue> withTransition = new LinkedHashMap<>(defaultState.values());
        withTransition.put("transitions", PoseControllerTest.json(List.of(PoseControllerTest.obj("next", "q.go"))));
        var controller = PoseControllerTest.controller(library(), PoseControllerTest.obj(
                "default", new JsonObject(withTransition), "next", nextState));
        PoseControllerTest.frame(controller, 0, 0, Map.of());
        PoseControllerTest.frame(controller, 1, STEP_NANOS, Map.of("go", 1.0));
        return controller;
    }

    private static double progressAt(PoseAnimationController controller, long frameId, double secondsAfterTransition) {
        long nanos = STEP_NANOS + Math.round(secondsAfterTransition * 60.0) * STEP_NANOS;
        PoseControllerTest.frame(controller, frameId, nanos, Map.of());
        return controller.controllerSnapshot().blendProgress();
    }

    @Test void linearCurveMatchesTheScalarTransitionItGeneralises() {
        var curved = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"),
                        "blend_transitions", curve("0", 1.0, "0.5", 0.0)));
        var scalar = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"), "blend_transition", 0.5));
        assertEquals(0.0, progressAt(curved, 2, 0.0), 1e-9);
        assertEquals(0.5, progressAt(curved, 3, 0.25), 1e-9);
        assertEquals(0.5, progressAt(scalar, 2, 0.25), 1e-9);
        assertEquals(1.0, progressAt(curved, 4, 0.5), 1e-9);
    }

    @Test void curvedTransitionsAreNotReducedToALinearRamp() {
        var curved = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"),
                        "blend_transitions", curve("0", 1.0, "0.1", 0.0, "0.5", 1.0)));
        var linear = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"), "blend_transition", 0.5));
        // Fast approach (0 -> 0.1s) then a return toward the outgoing pose: the entering weight must
        // peak and fall back, which no single scalar duration can express.
        assertEquals(0.5, progressAt(curved, 2, 0.05), 1e-9);
        assertEquals(0.1, progressAt(linear, 2, 0.05), 1e-9);
        assertEquals(0.5, progressAt(curved, 3, 0.3), 1e-9);
    }

    @Test void curveAloneDrivesTheTransitionWithoutAnyScalar() {
        var controller = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"),
                        "blend_transitions", curve("0", 1.0, "0.5", 0.0)));
        assertEquals(0.5, progressAt(controller, 2, 0.25), 1e-9);
        var settled = PoseControllerTest.frame(controller, 3, STEP_NANOS * 31, Map.of());
        assertEquals("next", controller.controllerSnapshot().state());
        assertArrayEquals(new float[]{0, 1, 0}, settled.pose().translations(), 1e-5f);
    }

    @Test void transitionEndsAtTheLastAuthoredPointEvenWhenTheCurveDoesNotReachZero() {
        var controller = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"),
                        "blend_transitions", curve("0", 1.0, "0.4", 0.4)));
        assertEquals(0.3, progressAt(controller, 2, 0.2), 1e-9);
        assertEquals(1.0, progressAt(controller, 3, 0.4), 1e-9);
    }

    @Test void shortestPathSelectsTheOutgoingCurveAndItsLength() {
        var outgoing = PoseControllerTest.obj("animations", List.of("a"), "blend_via_shortest_path", true,
                "blend_transitions", curve("0", 1.0, "1.0", 0.0));
        var incoming = PoseControllerTest.obj("animations", List.of("b"),
                "blend_transitions", curve("0", 1.0, "0.25", 0.0));
        var controller = enterNext(outgoing, incoming);
        assertEquals(0.5, progressAt(controller, 2, 0.5), 1e-9);
    }

    @Test void scalarFieldAlsoCarriesAPointCurveAndRejectsMalformedShapes() {
        var aliased = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"),
                        "blend_transition", curve("0", 1.0, "0.5", 0.0)));
        assertEquals(0.5, progressAt(aliased, 2, 0.25), 1e-9);
        var library = library();
        var numericCurve = PoseControllerTest.obj("default", PoseControllerTest.obj("animations", List.of("a"),
                "blend_transitions", PoseControllerTest.json(0.5)));
        assertEquals(MolangException.Reason.SYNTAX,
                assertThrows(MolangException.class, () -> PoseControllerTest.controller(library, numericCurve)).reason());
        var badKey = PoseControllerTest.obj("default", PoseControllerTest.obj("animations", List.of("a"),
                "blend_transitions", PoseControllerTest.obj("fast", 1.0)));
        assertEquals(MolangException.Reason.SYNTAX,
                assertThrows(MolangException.class, () -> PoseControllerTest.controller(library, badKey)).reason());
    }

    @Test void outOfRangeWeightsAreClampedAndSinglePointCurvesFallBackToTheScalar() {
        var clamped = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"),
                        "blend_transitions", curve("0", 5.0, "0.5", -3.0)));
        assertEquals(0.0, progressAt(clamped, 2, 0.0), 1e-9);
        assertEquals(1.0, progressAt(clamped, 3, 0.5), 1e-9);
        var single = enterNext(PoseControllerTest.obj("animations", List.of("a")),
                PoseControllerTest.obj("animations", List.of("b"), "blend_transition", 0.5,
                        "blend_transitions", curve("0", 1.0)));
        assertEquals(0.5, progressAt(single, 2, 0.25), 1e-9);
    }
}
