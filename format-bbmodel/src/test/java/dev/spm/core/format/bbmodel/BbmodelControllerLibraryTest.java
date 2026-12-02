package dev.spm.core.format.bbmodel;

import dev.spm.core.api.*;
import dev.spm.core.scene.MolangContext;
import dev.spm.core.scene.ScriptBudget;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The controller state machine a Host otherwise has to drive itself.
 *
 * <p>Discarding {@code animation_controllers} and letting a user pick clips by name loses the
 * authored state graph, so the selection logic lives here and is pinned by these tests.
 */
final class BbmodelControllerLibraryTest {
    private static final String CUBE =
            "{\"name\":\"cube\",\"uuid\":\"u1\",\"type\":\"cube\",\"from\":[0,0,0],\"to\":[8,8,8],"
                    + "\"origin\":[0,0,0],\"faces\":{\"east\":{\"uv\":[0,0,8,8],\"texture\":null}}}";

    private static ModelDocument read(String controllers) throws Exception {
        String source = "{\"meta\":{\"format_version\":\"4.10\",\"model_format\":\"free\"},\"name\":\"anim\","
                + "\"resolution\":{\"width\":64,\"height\":32},\"elements\":[" + CUBE + "],"
                + "\"outliner\":[{\"uuid\":\"g\",\"name\":\"body\",\"origin\":[0,0,0],\"children\":[\"u1\"]}]"
                + (controllers == null ? "" : ",\"animation_controllers\":" + controllers) + "}";
        return BbmodelJsonImporter.importJson(source.getBytes(StandardCharsets.UTF_8),
                DecodePolicy.conservative(), new ResourceBudget(64L << 20), new CancellationToken());
    }
    private static final String TWO_STATES = """
        [{"name":"movement","initial_state":"idle","states":{
            "idle":{"animations":["breath"],"transitions":[{"walk":"q.moving"}]},
            "walk":{"animations":[{"walk":0.5},{"head":1.0}],"transitions":[{"idle":"!q.moving"}]}}}]
        """;
    private static MolangContext context(Map<String, Double> queries) {
        return new MolangContext(queries, Map.of(), Map.of(),
                new ScriptBudget(100_000L, 32, new CancellationToken()));
    }

    @Test void aMachineStartsAtTheDeclaredStateAndSelectsItsClips() throws Exception {
        var library = BbmodelControllerLibrary.compile(read(TWO_STATES));
        assertEquals(List.of("movement"), library.names());
        assertEquals(1, library.controllerCount());
        var machine = library.machine("movement");
        assertEquals("idle", machine.state());
        assertEquals(List.of(new BbmodelControllerLibrary.ClipWeight("breath", 1.0)), machine.clips());
        assertTrue(library.contains("movement"));
        assertThrows(IllegalArgumentException.class, () -> library.controller("absent"));
    }

    @Test void transitionsFollowTheAuthoredMolangConditions() throws Exception {
        var machine = BbmodelControllerLibrary.compile(read(TWO_STATES)).machine("movement");
        assertFalse(machine.advance(context(Map.of("moving", 0.0))), "a false condition keeps the state");
        assertEquals("idle", machine.state());
        assertTrue(machine.advance(context(Map.of("moving", 1.0))));
        assertEquals("walk", machine.state());
        assertEquals(List.of(new BbmodelControllerLibrary.ClipWeight("walk", 0.5),
                new BbmodelControllerLibrary.ClipWeight("head", 1.0)), machine.clips(),
                "authored per-clip weights are preserved");
        assertTrue(machine.advance(context(Map.of("moving", 0.0))));
        assertEquals("idle", machine.state(), "the negated condition holds when the query is zero");
        assertTrue(machine.set("walk"), "a Host may name a state explicitly");
        assertFalse(machine.set("absent"));
        assertEquals("walk", machine.state());
    }

    @Test void unconditionalStringTransitionsFireImmediately() throws Exception {
        String controllers = """
            [{"name":"c","states":{"a":{"animations":["x"],"transitions":["b"]},
                                   "b":{"animations":["y"]}}}]
            """;
        var machine = BbmodelControllerLibrary.compile(read(controllers)).machine("c");
        assertEquals("a", machine.state());
        assertTrue(machine.advance(context(Map.of())));
        assertEquals("b", machine.state());
    }

    @Test void transitionsToUnknownStatesOrWithUnparsableConditionsAreDropped() throws Exception {
        String controllers = """
            [{"name":"c","states":{
                "a":{"animations":["x"],"transitions":[{"ghost":"q.moving"},{"b":"q.moving &&"}]},
                "b":{"animations":["y"]}}}]
            """;
        var library = BbmodelControllerLibrary.compile(read(controllers));
        var machine = library.machine("c");
        // Neither transition can fire: one targets an undeclared state, the other does not compile.
        assertFalse(machine.advance(context(Map.of("moving", 1.0))));
        assertEquals("a", machine.state());
        assertEquals(0, library.controller("c").states().get("a").transitions().size(),
                "only a transition to a declared state with a compilable condition survives");
    }

    @Test void aDocumentWithoutControllersCompilesToAnEmptyLibrary() throws Exception {
        var library = BbmodelControllerLibrary.compile(read(null));
        assertEquals(0, library.controllerCount());
        assertTrue(library.names().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> library.machine("absent"));
    }

    @Test void controllersMakeTheAnimationCapabilityExplicit() throws Exception {
        var withControllers = BbmodelAnimationLibrary.capabilities(read(TWO_STATES));
        assertTrue(withControllers.effective().contains("controllers"));
        var without = BbmodelAnimationLibrary.capabilities(read(null));
        assertFalse(without.effective().contains("controllers"));
    }
}
