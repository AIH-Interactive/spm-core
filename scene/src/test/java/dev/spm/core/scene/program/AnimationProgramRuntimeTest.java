package dev.spm.core.scene.program;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.spm.core.scene.MolangProgram;
import dev.spm.core.scene.MolangValue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Migrated from the host {@code AnimationProgramRuntime} tests: the same step schedule at every
 * render rate, the same refusal to extrapolate a missing input history, and the same complete
 * snapshot contract over typed channels.
 */
final class AnimationProgramRuntimeTest {

    private static AnimationProgramPlan plan(double period, Map<String, String> inputs, Set<String> writes,
                                             List<String> statements, List<String> poses) {
        return plan(period, inputs, Map.of(), writes, statements, poses);
    }

    private static AnimationProgramPlan plan(double period, Map<String, String> inputs, Map<String, String> times,
                                             Set<String> writes, List<String> statements, List<String> poses) {
        return new AnimationProgramPlan("test", "test", period, compile(statements), Set.of(), writes, Set.of(),
                inputs, times, compile(poses), AnimationProgramPlan.Phase.TIMELINE_START,
                AnimationProgramPlan.Recovery.REBUILD_PHYSICS_AND_OVERWRITE);
    }

    private static List<MolangProgram> compile(List<String> sources) {
        List<MolangProgram> result = new ArrayList<>(sources.size());
        for (String source : sources) {
            result.add(MolangProgram.compile(source));
        }
        return result;
    }

    @Test
    void replayAtFiveFrameRatesHasIdenticalPublishedSteps() {
        AnimationProgramRuntime.Snapshot reference = null;
        for (int fps : new int[] {15, 30, 60, 144, 240}) {
            var runtime = new AnimationProgramRuntime(
                    plan(.023, Map.of("sample", "sample"), Set.of("value"),
                            List.of("v.value=q.sample*10;"), List.of("q.sample*2")), 5);
            double[] lastRecorded = {-1};
            long[] lastStep = {-1};
            for (int frame = 0; frame <= fps * 3; frame++) {
                double time = frame / (double) fps;
                for (int tick = (int) lastRecorded[0] + 1; tick <= Math.floor(time * 20 + 1e-7); tick++) {
                    runtime.recordInput(tick / 20.0, Map.of("sample", Math.sin(tick * .17)));
                    lastRecorded[0] = tick;
                }
                runtime.advance(time, 5, 0);
                runtime.advance(time, 5, 0);
                var snapshot = runtime.snapshot();
                assertTrue(snapshot.step() >= lastStep[0], "the step index never regresses");
                lastStep[0] = snapshot.step();
            }
            var finalSnapshot = runtime.snapshot();
            assertEquals(130, finalSnapshot.step(), "three seconds at 60 Hz is 131 steps, fps=" + fps);
            if (reference == null) {
                reference = finalSnapshot;
            } else {
                assertEquals(reference.step(), finalSnapshot.step(), "fps=" + fps);
                assertEquals(reference.time(), finalSnapshot.time(), 0.0, "fps=" + fps);
                assertEquals(reference.variables(), finalSnapshot.variables(), "fps=" + fps);
                assertEquals(reference.poses().size(), finalSnapshot.poses().size(), "fps=" + fps);
                for (float pose : reference.poses().values()) {
                    assertTrue(finalSnapshot.poses().containsValue(pose), "fps=" + fps + " pose=" + pose);
                }
            }
        }
    }

    @Test
    void missingHistoryRecoversAndOldGenerationCannotPublish() {
        var runtime = new AnimationProgramRuntime(
                plan(.023, Map.of("sample", "sample"), Set.of(), List.of(), List.of()), 9);
        runtime.recordInput(0, Map.of("sample", 1.0));
        runtime.advance(0, 9, 0);
        assertNotNull(runtime.snapshot());
        long firstStep = runtime.snapshot().step();

        runtime.recordInput(.1, Map.of("sample", 2.0));
        runtime.advance(.1, 9, 0);
        var second = runtime.snapshot();
        assertNotNull(second);
        assertTrue(second.recovery(), "a hole in the input history forces a recovery step");
        assertEquals(firstStep + 1, second.step());

        runtime.advance(.09, 9, 0);
        assertEquals(second.step(), runtime.snapshot().step(), "time may not run backwards");
        runtime.advance(.12, 8, 0);
        assertEquals(second.step(), runtime.snapshot().step(), "a retired generation cannot publish");
        runtime.close();
        runtime.advance(1, 9, 0);
        assertNull(runtime.snapshot());
        assertTrue(runtime.closed());
    }

    @Test
    void longPauseRebuildsOnceInsteadOfReplayingSteps() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Set.of("value"),
                List.of("v.value=1;"), List.of()), 1);
        runtime.advance(0, 1, 0);
        assertEquals(0, runtime.snapshot().step());
        runtime.advance(100, 1, 0);
        assertEquals(1, runtime.snapshot().step(), "a 100 second jump is one recovery step");
        assertEquals(100.0, runtime.snapshot().time(), 0.0);
        assertTrue(runtime.snapshot().recovery());
        runtime.advance(100.03, 1, 0);
        assertFalse(runtime.snapshot().recovery());
        assertEquals(MolangValue.number(1.0), runtime.snapshot().variables().get("value"));
    }

    @Test
    void evaluatorReusesOrderedStatementsAndPublishesEveryChannel() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Set.of("a", "b"),
                List.of("v.a=2;v.b=v.a+3;v.a=7;"), List.of("720+v.a", "v.b")), 3);
        var snapshot = runtime.evaluate(new AnimationProgramRuntime.Step(3, 1, 0, 0, true, Map.of()));
        assertNotNull(snapshot);
        assertEquals(7.0, snapshot.variables().get("a").number());
        assertEquals(5.0, snapshot.variables().get("b").number());
        assertEquals(2, snapshot.poses().size());
        var poses = new ArrayList<>(snapshot.poses().values());
        assertTrue(poses.contains(727f), poses::toString);
        assertTrue(poses.contains(5f), poses::toString);
        for (MolangProgram expression : snapshot.poses().keySet()) {
            assertTrue(runtime.plan().poseExpressions().contains(expression),
                    "pose keys stay identical to the plan's compiled expressions");
        }
    }

    @Test
    void runtimePublishesOriginalBooleanAndStringStateTypes() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Set.of("motion", "flag", "label"),
                List.of("v.motion=1;v.flag=(1==1);v.label='safe';"), List.of()), 7);
        var snapshot = runtime.evaluate(new AnimationProgramRuntime.Step(7, 1, 0, 0, true, Map.of()));
        assertNotNull(snapshot);
        assertTrue(snapshot.variables().get("flag") instanceof MolangValue.BooleanValue,
                snapshot.variables().get("flag")::toString);
        assertTrue(snapshot.variables().get("flag").truth());
        assertEquals("safe", ((MolangValue.TextValue) snapshot.variables().get("label")).value());
        assertEquals(1.0, snapshot.variables().get("motion").number());
    }

    @Test
    void unwrittenOutputsPublishZeroRatherThanAbsence() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Set.of("a", "missing"),
                List.of("v.a=1;"), List.of("v.a")), 4);
        var snapshot = runtime.evaluate(new AnimationProgramRuntime.Step(4, 1, 0, 0, true, Map.of()));
        assertNotNull(snapshot);
        assertEquals(1.0, snapshot.variables().get("a").number());
        assertEquals(0.0, snapshot.variables().get("missing").number());
        assertEquals(1, snapshot.poses().size());
        assertEquals(1f, snapshot.poses().values().iterator().next(), 0f);
        assertTrue(runtime.poses().isEmpty(), "evaluate does not publish; advance does");
    }

    @Test
    void lifeTimeIsAbsentUnlessThePlanDeclaresIt() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Set.of("a"),
                List.of("v.a=q.life_time;"), List.of()), 4);
        runtime.evaluate(new AnimationProgramRuntime.Step(4, 1, 0, 0, true, Map.of()));
        var atRuntime = runtime.evaluate(new AnimationProgramRuntime.Step(4, 2, .1, .1, false, Map.of()));
        assertNotNull(atRuntime);
        assertEquals(0.0, atRuntime.variables().get("a").number(), "life_time is not supplied unless plan.times says so");
    }

    @Test
    void invalidateAndRecoverDropsHistoryAndForcesARecoveryStep() {
        var runtime = new AnimationProgramRuntime(
                plan(.023, Map.of("sample", "sample"), Set.of("value"), List.of("v.value=q.sample;"), List.of()), 2);
        runtime.recordInput(0, Map.of("sample", 1.0));
        runtime.advance(0, 2, 0);
        assertEquals(1, runtime.historySize());
        runtime.invalidateAndRecover();
        assertEquals(0, runtime.historySize());
        assertTrue(runtime.recoveryPending());
        runtime.recordInput(.5, Map.of("sample", 3.0));
        runtime.advance(.5, 2, 0);
        assertTrue(runtime.snapshot().recovery());
        assertEquals(3.0, runtime.snapshot().variables().get("value").number());
    }

    @Test
    void publishCopiesSnapshotVariablesIntoAHostMap() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Map.of("life_time", "life_time"),
                Set.of("value"), List.of("v.value=q.life_time;"), List.of()), 6);
        Map<String, MolangValue> host = new LinkedHashMap<>();
        runtime.publish(host);
        assertTrue(host.isEmpty(), "no snapshot before the first step");
        runtime.advance(0, 6, 0);
        runtime.advance(0.046, 6, 0.5);
        runtime.publish(host);
        assertEquals(1, host.size());
        assertEquals(0.046 + 0.5, host.get("value").number(), 1e-12);
    }

    @Test
    void nonFiniteOrBackwardsAdvanceIsIgnored() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Set.of("value"),
                List.of("v.value=1;"), List.of()), 1);
        runtime.advance(Double.NaN, 1, 0);
        assertNull(runtime.snapshot());
        runtime.advance(0, 1, 0);
        long step = runtime.snapshot().step();
        runtime.advance(-1, 1, 0);
        assertEquals(step, runtime.snapshot().step());
    }

    @Test
    void lifeOffsetPlacesLifeTimeAgainstTheClipStart() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Map.of("life_time", "life_time"),
                Set.of("value"), List.of("v.value=q.life_time;"), List.of()), 8);
        runtime.advance(1.0, 8, 10.0);
        assertEquals(11.0, runtime.snapshot().variables().get("value").number(), 0.0);
        assertEquals(1.0, runtime.snapshot().time(), 0.0);
    }

    @Test
    void snapshotIsAnImmutableCompleteValue() {
        var runtime = new AnimationProgramRuntime(plan(.023, Map.of(), Set.of("value"),
                List.of("v.value=1;"), List.of("v.value")), 1);
        runtime.advance(0, 1, 0);
        var snapshot = runtime.snapshot();
        assertSame(snapshot, runtime.snapshot());
        assertEquals(1, snapshot.generation());
        assertTrue(snapshot.recovery());
    }
}
