package dev.spm.core.scene;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * State-level {@code sound_effects} follow the reference transition algorithm:
 * {@code BedrockAnimationController.transition} first stops every sound the controller started
 * (BedrockAnimationController.java:266), then evaluates the leaving state's {@code on_exit}
 * (273-275), the entering state's {@code on_entry} (277-280) and finally plays the entering state's
 * {@code sound_effects} (281-285). It runs only on a real state change: a transition whose target is
 * the state already visited in that update is refused (line 251-253), and every state sound is played
 * with instance id 0, i.e. without any same-id dedupe (SoundInstanceManager.java:65-67), so the only
 * thing preventing a repeat is the transition itself being a rising edge.
 */
class StateSoundTransitionTest {
    private static final long STEP = 16_666_667L;

    private static PoseAnimationLibrary clips() {
        return library(obj("a", obj("animation_length", 1, "loop", true,
                "bones", obj("root", obj("position", List.of(16, 0, 0))))));
    }

    private static List<String> resources(PoseFrame frame) {
        return frame.effects().stream().map(EffectCommand::resource).toList();
    }

    @Test void enteringAnotherStateStopsTheSoundsTheLeavingStateStarted() {
        var controller = controller(clips(), obj(
                "default", obj("sound_effects", List.of("enter.sound"), "transitions", List.of(obj("next", "q.go"))),
                "next", obj("sound_effects", List.of("next.sound"))));
        assertEquals(List.of("enter.sound"), resources(frame(controller, 0, 0, Map.of())));
        var transition = frame(controller, 1, STEP, Map.of("go", 1.0));
        assertEquals(List.of("ysm.stop_all_sounds", "next.sound"), resources(transition));
        EffectCommand stop = transition.effects().get(0);
        // The stop is a controller-scoped request carried on the transition step, before the new sounds.
        assertEquals("ysm.stop_all_sounds", stop.kind());
        assertEquals(1, stop.step());
        assertEquals(Map.of(), stop.parameters());
        assertTrue(stop.arguments().isEmpty());
    }

    @Test void stayingInOneStateDoesNotRetriggerItsSounds() {
        var controller = controller(clips(), obj(
                "default", obj("animations", List.of("a"), "sound_effects", List.of("enter.sound"))));
        assertEquals(List.of("enter.sound"), resources(frame(controller, 0, 0, Map.of())));
        assertTrue(resources(frame(controller, 1, STEP, Map.of())).isEmpty());
        assertTrue(resources(frame(controller, 2, 2 * STEP, Map.of())).isEmpty());
    }

    @Test void aStateWithoutSoundsIsLeftSilently() {
        var controller = controller(clips(), obj(
                "default", obj("transitions", List.of(obj("next", "q.go"))),
                "next", obj("animations", List.of("a"), "sound_effects", List.of("next.sound"))));
        assertTrue(resources(frame(controller, 0, 0, Map.of())).isEmpty());
        assertEquals(List.of("next.sound"), resources(frame(controller, 1, STEP, Map.of("go", 1.0))));
    }

    @Test void leavingAndReenteringAStateStopsOnceAndThenReplaysItsSounds() {
        var controller = controller(clips(), obj(
                "default", obj("animations", List.of("a"), "sound_effects", List.of("a.sound"),
                        "transitions", List.of(obj("other", "q.one"))),
                "other", obj("animations", List.of("a"), "transitions", List.of(obj("default", "q.two")))));
        assertEquals(List.of("a.sound"), resources(frame(controller, 0, 0, Map.of())));
        // `other` owns no sounds, so only the leaving state's stop is emitted.
        assertEquals(List.of("ysm.stop_all_sounds"), resources(frame(controller, 1, STEP, Map.of("one", 1.0))));
        // Re-entering `default` is a new rising edge: its sounds play again.
        assertEquals(List.of("a.sound"), resources(frame(controller, 2, 2 * STEP, Map.of("two", 1.0))));
    }

    @Test void aRejectedFramePublishesNeitherTheStopNorTheSoundRisingEdge() {
        var failing = library(obj(
                "bad", obj("animation_length", 1, "loop", true,
                        "bones", obj("root", obj("position", List.of("q.fail ? math.sqrt(-1) : 0", 0, 0))))));
        var controller = controller(failing, obj(
                "default", obj("sound_effects", List.of("enter.sound"), "transitions", List.of(obj("next", "q.go"))),
                "next", obj("animations", List.of("bad"), "sound_effects", List.of("next.sound"))));
        frame(controller, 0, 0, Map.of());
        assertThrows(MolangException.class, () -> frame(controller, 1, STEP, Map.of("go", 1.0, "fail", 1.0)));
        assertEquals("default", controller.controllerSnapshot().state());
        // The retry re-derives the whole transition, so the stop cue is not lost with the failed frame.
        var retry = frame(controller, 1, STEP, Map.of("go", 1.0));
        assertEquals(List.of("ysm.stop_all_sounds", "next.sound"), resources(retry));
    }
}
