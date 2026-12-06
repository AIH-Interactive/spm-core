package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.api.Skeleton;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.spm.core.scene.PoseControllerTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Company-entity variable sharing, pinned to the reference ownership model: one {@code MolangMemory}
 * per animatable entity ({@code AnimationProcessor.java:44}, used for every controller it ticks at
 * 58-62 and 75-83, exposed as {@code MolangContext.scopedStorage()} at MolangContext.java:141-144 and
 * bound to {@code v}/{@code variable} by {@code ScopedVariableBinding.java:34-42}). {@code c.*} stays
 * per animation player ({@code AnimationContext.java:12}, {@code AnimationPlayer.java:47}), which is
 * what {@code memberScope} already gives each coded controller member.
 */
class SharedVariableScopeTest {
    private static final long STEP = 16_666_667L;

    private static PoseAnimationLibrary emptyLibrary() {
        return PoseAnimationLibrary.decode(obj("animations", obj()),
                new Skeleton(List.of("root"), new int[]{-1}, new float[3]), budget());
    }

    private static PoseAnimationController owner(PoseAnimationLibrary library, JsonObject states, MolangVariableScope scope) {
        var definition = PoseControllerDefinition.decode(
                obj("animation_controllers", obj("controller.test", obj("states", states))), "controller.test", library, budget());
        return new PoseAnimationController(library, definition, BonePose.identity(1), 120, 42, Map.of(), MolangHooks.empty(), scope);
    }

    private static PoseFrame frame(PoseAnimationController controller, long id, long nanos) {
        return controller.evaluate(id, nanos, new SceneInputs(Map.of()), budget());
    }

    @Test void twoControllersOfOneEntityShareTheVariableNamespace() {
        var scope = new MolangVariableScope();
        var library = emptyLibrary();
        var writer = owner(library, obj("default", obj("on_entry", List.of("v.shared = (v.shared ?? 0) + 1;" ))), scope);
        var reader = owner(library, obj("default", obj("on_entry", List.of("v.read = v.shared ?? -1;"))), scope);
        assertEquals(1, frame(writer, 0, 0).variables().get("shared"));
        assertEquals(1, scope.variables().get("shared").number());
        assertEquals(1, frame(reader, 0, 0).variables().get("read"));
        // The reader's own frame republishes the merged namespace, so the writer sees it next frame.
        var writerAgain = frame(writer, 1, STEP);
        assertEquals(1, writerAgain.variables().get("read"));
        assertEquals(1, scope.variables().get("read").number());
    }

    @Test void aSceneInstanceAndAControllerShareTheSameNamespace() {
        var scope = new MolangVariableScope();
        var clip = new AnimationClip("clip", 1, true, Map.of(), List.of());
        var scene = new SceneInstance(new SceneDefinition(clip, MolangProgram.compile("v.from_scene = (v.from_scene ?? 0) + 7;"),
                Map.of(), Map.of()), null, 120, 0, scope);
        scene.evaluate(0, 0, new SceneInputs(Map.of()), budget());
        var advanced = scene.evaluate(1, STEP, new SceneInputs(Map.of()), budget());
        assertEquals(7, advanced.variables().get("from_scene"), 1e-9);
        var controller = owner(emptyLibrary(), obj("default", obj("on_entry", List.of("v.seen = v.from_scene ?? -1; v.back = 1;"))), scope);
        var controllerFrame = frame(controller, 0, 0);
        assertEquals(7, controllerFrame.variables().get("seen"), 1e-9);
        assertEquals(1, scope.variables().get("back").number());
        var sceneAgain = scene.evaluate(2, 2 * STEP, new SceneInputs(Map.of()), budget());
        assertEquals(1, sceneAgain.variables().get("back"), 1e-9);
    }

    @Test void ownersWithoutAScopeKeepPrivateStorage() {
        var library = emptyLibrary();
        var writer = owner(library, obj("default", obj("on_entry", List.of("v.shared = (v.shared ?? 0) + 1;"))), null);
        var reader = owner(library, obj("default", obj("on_entry", List.of("v.read = v.shared ?? -1;"))), null);
        assertEquals(1, frame(writer, 0, 0).variables().get("shared"));
        assertEquals(-1, frame(reader, 0, 0).variables().get("read"));
        assertEquals(1, frame(writer, 1, STEP).variables().get("shared"));
    }

    /**
     * The scope carries {@code v.*} only. {@code c.*} is the per-animation-player namespace of the
     * reference ({@code AnimationContext}), which a plain pose controller does not own at all, so a
     * {@code c.*} write is neither exported to the scope nor visible to a sibling owner.
     */
    @Test void theScopeCarriesEntityVariablesButNoContextVariables() {
        var scope = new MolangVariableScope();
        var library = emptyLibrary();
        var writer = owner(library, obj("default", obj("on_entry", List.of("c.local = 5; v.exported = 1;"))), scope);
        var reader = owner(library, obj("default", obj("on_entry", List.of("v.mirror = c.local ?? -1;"))), scope);
        var written = frame(writer, 0, 0);
        assertFalse(written.variables().containsKey("local"));
        assertEquals(1, written.variables().get("exported"));
        var read = frame(reader, 0, 0);
        assertEquals(1, read.variables().get("exported"));
        assertEquals(-1, read.variables().get("mirror"));
    }

    @Test void aRejectedFramePublishesNothingToTheSharedScope() {
        var scope = new MolangVariableScope();
        var failing = owner(emptyLibrary(), obj("default", obj("on_entry", List.of("v.bad = math.sqrt(-1);"))), scope);
        assertThrows(MolangException.class, () -> frame(failing, 0, 0));
        assertTrue(scope.variables().isEmpty());
        assertEquals(Map.of(), failing.typedVariables());
    }

    @Test void clearingTheScopeResetsEveryOwnerAtTheEntityLevel() {
        var scope = new MolangVariableScope();
        var library = emptyLibrary();
        var writer = owner(library, obj("default", obj("on_entry", List.of("v.shared = 4;"))), scope);
        var reader = owner(library, obj("default", obj("on_entry", List.of("v.read = v.shared ?? -1;"))), scope);
        frame(writer, 0, 0);
        assertEquals(4, frame(reader, 0, 0).variables().get("read"));
        scope.clear();
        assertTrue(scope.variables().isEmpty());
        // A fresh owner starts from the cleared namespace; an already-entered state keeps its own reads.
        var fresh = owner(library, obj("default", obj("on_entry", List.of("v.read = v.shared ?? -1;"))), scope);
        assertEquals(-1, frame(fresh, 0, 0).variables().get("read"));
    }

    @Test void theScopeExposesImmutableSnapshots() {
        var scope = new MolangVariableScope();
        var writer = owner(emptyLibrary(), obj("default", obj("on_entry", List.of("v.shared = 2;"))), scope);
        frame(writer, 0, 0);
        assertThrows(UnsupportedOperationException.class, () -> scope.variables().put("x", MolangValue.number(1)));
        scope.restore(Map.of("seeded", MolangValue.number(9)));
        assertEquals(9, scope.variables().get("seeded").number());
    }
}
