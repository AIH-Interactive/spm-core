package dev.spm.core.scene.program;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Migrated and extended from the host {@code PhysicsManager} expectations: node identity (shared
 * first order, per-bone second order), the recovery window, and NaN containment.
 */
final class AdaptivePhysicsGraphTest {

    private static AdaptivePhysicsGraph started() {
        var graph = new AdaptivePhysicsGraph();
        graph.updateSimulation(0, true);
        return graph;
    }

    @Test
    void nodeCapacityEvictsTheLeastRecentlyTouchedAndWarnsExactlyOnce() {
        List<String> warnings = new ArrayList<>();
        var graph = new AdaptivePhysicsGraph((format, arguments) -> warnings.add(format + " " + List.of(arguments)));
        graph.updateSimulation(0, true);
        int extra = 4;
        for (int name = 0; name < AdaptivePhysicsGraph.MAX_NODES + extra; name++) {
            assertEquals((float) name, graph.sampleFirst(name, name, 1f), "a new node starts at its input");
        }
        assertEquals(AdaptivePhysicsGraph.MAX_NODES, graph.nodeCount(), "the ceiling is never exceeded");
        assertTrue(graph.capacityWarningEmitted());
        assertEquals(1, warnings.size(), warnings::toString);
        assertTrue(warnings.get(0).contains(String.valueOf(AdaptivePhysicsGraph.MAX_NODES)), warnings.get(0));
        assertTrue(warnings.get(0).contains("FIRST:0"), "the evicted sample quotes the oldest identity");
        assertTrue(warnings.get(0).contains("FIRST:" + AdaptivePhysicsGraph.MAX_NODES),
                "the warning names the first admitted request");

        // The newest request is still resident: a same-step read returns its stored value.
        int newest = AdaptivePhysicsGraph.MAX_NODES + extra - 1;
        assertEquals((float) newest, graph.sampleFirst(newest, -1f, 1f));
        // The oldest keys were the evicted ones: they start a fresh node at the new input.
        assertEquals(-5f, graph.sampleFirst(0, -5f, 1f));
        assertEquals(AdaptivePhysicsGraph.MAX_NODES, graph.nodeCount(), "eviction admits one, drops one");
        assertEquals(1, warnings.size(), "the capacity warning is emitted once per generation");
    }

    @Test
    void capacityWarningBudgetResetsWhenTheGenerationRetires() {
        var graph = new AdaptivePhysicsGraph((format, arguments) -> { });
        graph.updateSimulation(0, true);
        for (int name = 0; name < AdaptivePhysicsGraph.MAX_NODES; name++) {
            graph.sampleFirst(name, name, 1f);
        }
        assertFalse(graph.capacityWarningEmitted());
        graph.sampleFirst(AdaptivePhysicsGraph.MAX_NODES, 0f, 1f);
        assertTrue(graph.capacityWarningEmitted());
        graph.clear();
        assertFalse(graph.capacityWarningEmitted(), "a retired generation starts with a fresh budget");
        assertEquals(0, graph.nodeCount());
    }

    @Test
    void firstSampleReturnsTheInputAndOneStepMovesTowardsIt() {
        var graph = started();
        assertEquals(3f, graph.sampleFirst(7, 3f, 2f));
        graph.updateSimulation(.02, false);
        float moved = graph.sampleFirst(7, 9f, 2f);
        assertEquals(3.06f, moved, 1e-6f);
        // A second read in the same program step must not integrate again.
        assertEquals(moved, graph.sampleFirst(7, 3f, 2f));
    }

    @Test
    void firstOrderNodesAreSharedAcrossBoneScopes() {
        var graph = started();
        graph.pushScope(1);
        assertEquals(4f, graph.sampleFirst(7, 4f, 1f));
        graph.popScope();
        graph.updateSimulation(.02, false);
        graph.pushScope(2);
        float shared = graph.sampleFirst(7, 20f, 1f);
        graph.popScope();
        assertEquals(4.32f, shared, 1e-6f);
        graph.pushScope(1);
        assertEquals(shared, graph.sampleFirst(7, 4f, 1f), "first order is deliberately shared");
        graph.popScope();
        assertEquals(1, graph.nodeCount());
    }

    @Test
    void secondOrderNodesAreIsolatedPerBoneScope() {
        var graph = started();
        graph.pushScope(1);
        float first = graph.sampleSecond(7, 0f, 1f, .5f, 1f);
        graph.popScope();
        graph.pushScope(2);
        float second = graph.sampleSecond(7, 10f, 1f, .5f, 1f);
        graph.popScope();
        assertEquals(0f, first);
        assertEquals(10f, second);
        assertEquals(2, graph.nodeCount());

        graph.updateSimulation(BoundedStepClock.STEP, false);
        graph.pushScope(1);
        graph.sampleSecond(7, 10f, 1f, .5f, 1f);
        graph.popScope();
        graph.pushScope(2);
        graph.sampleSecond(7, 10f, 1f, .5f, 1f);
        graph.popScope();
        graph.updateSimulation(BoundedStepClock.STEP * 2, false);
        graph.pushScope(1);
        float warmFirst = graph.sampleSecond(7, 10f, 1f, .5f, 1f);
        graph.popScope();
        graph.pushScope(2);
        float warmSecond = graph.sampleSecond(7, 10f, 1f, .5f, 1f);
        graph.popScope();
        assertTrue(warmFirst > 0f && warmFirst < 10f, "scope 1 integrates from its own state: " + warmFirst);
        assertEquals(10f, warmSecond, 0f);
        assertNotEquals(warmFirst, warmSecond);
    }

    @Test
    void scopedSamplingMatchesStackSampling() {
        var stacked = started();
        stacked.pushScope(3);
        float expected = stacked.sampleSecond(11, 5f, 2f, .7f, 1f);
        stacked.popScope();
        var explicit = started();
        assertEquals(expected, explicit.sampleSecondScoped(3, 11, 5f, 2f, .7f, 1f));
        assertNull(explicit.currentScope());
        assertNull(stacked.currentScope());
    }

    @Test
    void recoveryRebuildsAtTheCurrentInputInsteadOfIntegrating() {
        var graph = started();
        assertEquals(3f, graph.sampleFirst(7, 3f, 2f));
        graph.updateSimulation(4, true);
        assertEquals(9f, graph.sampleFirst(7, 9f, 2f), "recovery snaps to the current input");
        assertEquals(9f, graph.sampleFirst(7, 9f, 2f));
    }

    @Test
    void gapWiderThanTheRecoveryWindowRebuildsAndABackwardsStepRebuilds() {
        var graph = started();
        graph.sampleFirst(7, 3f, 2f);
        graph.updateSimulation(AdaptivePhysicsGraph.RECOVERY_SECONDS + 1e-6, false);
        assertEquals(9f, graph.sampleFirst(7, 9f, 2f));

        var backwards = started();
        backwards.sampleFirst(7, 3f, 2f);
        backwards.updateSimulation(1, false);
        assertEquals(9f, backwards.sampleFirst(7, 9f, 2f), "a rewind is a rebuild, not an error");

        var inside = started();
        inside.sampleFirst(7, 3f, 2f);
        inside.updateSimulation(AdaptivePhysicsGraph.RECOVERY_SECONDS, false);
        float integrated = inside.sampleFirst(7, 9f, 2f);
        assertTrue(integrated > 3f && integrated < 9f, "a gap inside the window still integrates");
    }

    @Test
    void untouchedNodesAreEvictedAfterThirtySeconds() {
        // The sweep belongs to the tick-domain entry point, exactly as in the host solver.
        var graph = new AdaptivePhysicsGraph();
        graph.update(0);
        graph.sampleFirst(7, 5f, 2f);
        assertEquals(1, graph.nodeCount());
        for (int tick = 1; tick <= AdaptivePhysicsGraph.STALE_SWEEP_INTERVAL; tick++) {
            graph.update(tick * 40.0);
        }
        assertTrue(graph.time() > 100, "the sweep ran at " + graph.time() + " seconds");
        assertEquals(0, graph.nodeCount(), "a node older than 30 seconds is dropped");
        assertEquals(7f, graph.sampleFirst(7, 7f, 2f), "the replacement starts at its input");
    }

    @Test
    void recentlyTouchedNodesSurviveTheSweep() {
        var graph = new AdaptivePhysicsGraph();
        graph.update(0);
        graph.sampleFirst(7, 5f, 2f);
        for (int tick = 1; tick <= AdaptivePhysicsGraph.STALE_SWEEP_INTERVAL; tick++) {
            graph.update(tick * 40.0);
            graph.sampleFirst(7, 5f, 2f);
        }
        assertEquals(1, graph.nodeCount());
    }

    @Test
    void clearRetiresTheGenerationAndStartsFreshNodes() {
        var graph = started();
        graph.sampleFirst(7, 3f, 2f);
        long generation = graph.generation();
        graph.clear();
        assertEquals(generation + 1, graph.generation());
        assertEquals(0, graph.nodeCount());
        assertTrue(graph.sampleFirst(7, 9f, 2f) == 9f);
    }

    @Test
    void nonFiniteInputNeverPoisonsAnode() {
        var graph = started();
        assertEquals(0f, graph.sampleFirst(7, Float.NaN, 2f));
        graph.updateSimulation(.02, false);
        assertEquals(0f, graph.sampleFirst(7, Float.NaN, 2f));
        graph.updateSimulation(1, true);
        assertEquals(0f, graph.sampleFirst(7, Float.NaN, 2f));
    }

    @Test
    void tickDomainEntryPointUsesTwentiethsOfASecond() {
        var graph = new AdaptivePhysicsGraph();
        graph.update(20);
        assertEquals(1.0, graph.time(), 0.0);
        assertEquals(2f, graph.sampleFirst(7, 2f, 2f));
        graph.update(21);
        assertEquals(1.05, graph.time(), 1e-12);
        assertFalse(graph.recovery());
    }

    @Test
    void secondOrderSurvivesAZeroFrequencyAndNonFiniteArguments() {
        float step = (float) BoundedStepClock.STEP;
        var spring = new AdaptivePhysicsGraph.SecondOrder(0, 0f, .8f, 1f);
        spring.setArgs(10f, 0f, .8f, 1f);
        spring.update(step);
        assertTrue(Float.isFinite(spring.getValue()));

        var analytic = new AdaptivePhysicsGraph.SecondOrder(0, 0f, .8f, 1f, true);
        analytic.setArgs(5f, 0f, .8f, 1f);
        analytic.update(step);
        assertEquals(5f, analytic.getValue(), 0f, "zero frequency snaps instead of dividing by zero");

        var poisoned = new AdaptivePhysicsGraph.SecondOrder(1, 1, .5f, 1);
        poisoned.setArgs(Float.NaN, 1, .5f, 1);
        poisoned.update(step);
        assertEquals(1f, poisoned.getValue(), 0f);
    }
}
