package dev.spm.core.scene.program;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.spm.core.scene.MolangProgram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Kernel-side fixed point for {@link AnimationProgramRuntime}: one fixed input script, one exact
 * expected trace, bit-for-bit.
 *
 * <p><strong>M5 contract.</strong> The host thin shell must replay exactly this script — 1,000 frames
 * at 60 Hz with 20 Hz input observations, three late frames, one rewind, one non-finite observation,
 * a 100 second pause and a mid-run {@code lifeOffset} change — and produce the same numbers. Any
 * difference in {@code Snapshot.variables}/{@code Snapshot.poses} is an equivalence failure, not a
 * rounding tolerance: the plan's M1.3 gate asks for {@code error == 0}. That is why every value in
 * {@code golden-trace.json} is a {@link Double#toHexString(double)} literal instead of a decimal, and
 * why the script uses only exact arithmetic ({@code *0.75}, inputs that are multiples of 1/16) —
 * no {@code math.sin}, whose last bit is not specified across platforms.
 *
 * <p>The trace is a text artifact compared as text (the {@code scene} module has no JSON
 * dependency, and adding one would change a build file this task must not touch); its shape is JSON
 * so a human and the M5 harness can both read it. If the file is missing this test writes it and
 * fails once: a deleted baseline is never silently re-baselined by a passing run.
 *
 * <p>One row is captured per {@code advance}, not per executed step: a host observes the published
 * snapshot, so that is the surface being pinned. The row still fingerprints every step — it carries
 * the step id (a dropped or duplicated step shifts every later id) and {@code accum} is a decaying
 * accumulator ({@code accum = accum * 0.75 + sample}), so any missing intermediate step changes
 * every following {@code accum} value.
 */
final class AnimationProgramRuntimeGoldenTest {

    private static final Path TRACE = Path.of("src", "test", "resources", "program", "golden-trace.json");
    private static final long GENERATION = 11;
    private static final double PERIOD = 0.023;
    private static final double FPS = 60.0;
    private static final int FRAMES = 1000;
    private static final double SEEK_OFFSET = 2.5;

    @Test
    void goldenTraceIsExactlyReproduced() throws IOException {
        String rendered = render();
        String steps = rendered.substring(rendered.indexOf("\"steps\""));
        assertFalse(steps.contains("NaN"), "a golden row must never publish a non-finite value");
        assertFalse(steps.contains("Infinity"), "a golden row must never publish an infinite value");
        assertTrue(steps.contains(",true]"), "the script must exercise at least one recovery step");
        String expectedDocument = rendered + "\n";
        if (!Files.exists(TRACE)) {
            Files.createDirectories(TRACE.getParent());
            Files.writeString(TRACE, expectedDocument, StandardCharsets.UTF_8);
            fail("Created the golden trace at " + TRACE.toAbsolutePath()
                    + ": re-run to verify it. This file is the M5 comparison baseline.");
        }
        String expected = Files.readString(TRACE, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(expected, expectedDocument, firstDifference(expected, expectedDocument));
    }

    private static String firstDifference(String expected, String actual) {
        String[] left = expected.split("\n", -1);
        String[] right = actual.split("\n", -1);
        int limit = Math.min(left.length, right.length);
        for (int line = 0; line < limit; line++) {
            if (!left[line].equals(right[line])) {
                return "golden trace differs at line " + (line + 1)
                        + "\n  file:   " + left[line]
                        + "\n  kernel: " + right[line]
                        + "\n(delete " + TRACE.toAbsolutePath() + " only when the change is intended)";
            }
        }
        return "golden trace length differs: file=" + left.length + " lines, kernel=" + right.length + " lines";
    }

    /**
     * Runs the script and renders the trace. Deterministic by construction: no clocks, no
     * randomness, no hash-ordered iteration, all arithmetic exact.
     */
    private static String render() {
        AnimationProgramPlan plan = plan();
        var runtime = new AnimationProgramRuntime(plan, GENERATION);
        List<String> rows = new ArrayList<>();
        long[] lastStep = {-1};
        int[] recorded = {-1};

        for (int frame = 0; frame < FRAMES; frame++) {
            double time = frame / FPS;
            recordUpTo(runtime, recorded, time);
            runtime.advance(time, GENERATION, 0);
            capture(rows, runtime, plan, lastStep);
        }
        double last = (FRAMES - 1) / FPS;

        // Three late frames: the same accepted observation repeated. No new step may be published.
        for (int repeat = 0; repeat < 3; repeat++) {
            runtime.advance(last, GENERATION, 0);
            capture(rows, runtime, plan, lastStep);
        }
        // A rewind is refused, not integrated.
        runtime.advance(0.0, GENERATION, 0);
        capture(rows, runtime, plan, lastStep);

        // A non-finite observation is rejected before any statement runs: the step is not published.
        runtime.recordInput(16.700, Map.of("sample", Double.NaN));
        runtime.advance(16.700, GENERATION, 0);
        capture(rows, runtime, plan, lastStep);
        runtime.advance(16.750, GENERATION, 0);
        capture(rows, runtime, plan, lastStep);
        runtime.recordInput(16.800, Map.of("sample", sampleFor(336)));
        runtime.advance(16.800, GENERATION, 0);
        capture(rows, runtime, plan, lastStep);

        // A 100 second pause: one recovery step at the resumed observation, never a replay.
        runtime.recordInput(116.800, Map.of("sample", sampleFor(2336)));
        runtime.advance(116.800, GENERATION, 0);
        capture(rows, runtime, plan, lastStep);

        // A seek: the same clip re-anchored, so life_time jumps by 2.5 seconds.
        runtime.recordInput(116.850, Map.of("sample", sampleFor(2337)));
        runtime.advance(116.850, GENERATION, SEEK_OFFSET);
        capture(rows, runtime, plan, lastStep);
        runtime.recordInput(116.900, Map.of("sample", sampleFor(2338)));
        runtime.advance(116.900, GENERATION, SEEK_OFFSET);
        capture(rows, runtime, plan, lastStep);

        long finalStep = rows.isEmpty() ? -1 : reachedStep(runtime);
        assertTrue(finalStep >= 0, "the script must publish at least one step");
        runtime.close();
        assertNull(runtime.snapshot(), "close retires the snapshot");
        return document(plan, rows);
    }

    private static long reachedStep(AnimationProgramRuntime runtime) {
        return runtime.snapshot() == null ? -1 : runtime.snapshot().step();
    }

    private static void recordUpTo(AnimationProgramRuntime runtime, int[] recorded, double time) {
        int upto = (int) Math.floor(time * 20 + 1e-7);
        for (int tick = recorded[0] + 1; tick <= upto; tick++) {
            runtime.recordInput(tick / 20.0, Map.of("sample", sampleFor(tick)));
            recorded[0] = tick;
        }
    }

    /** Exact binary fractions only: {@code 0.0625 == 1/16}, so every input bit is platform exact. */
    private static double sampleFor(int tick) {
        return ((tick * 37) % 19) * 0.0625 - 0.5;
    }

    private static void capture(List<String> rows, AnimationProgramRuntime runtime, AnimationProgramPlan plan,
                               long[] lastStep) {
        var snapshot = runtime.snapshot();
        if (snapshot == null || snapshot.step() == lastStep[0]) {
            return;
        }
        lastStep[0] = snapshot.step();
        rows.add("    [\"" + snapshot.step()
                + "\",\"" + hex(snapshot.time())
                + "\",\"" + hex(number(snapshot, "accum"))
                + "\",\"" + hex(number(snapshot, "phase"))
                + "\",\"" + poseHex(snapshot, plan, 0)
                + "\",\"" + poseHex(snapshot, plan, 1)
                + "\"," + snapshot.recovery() + "]");
    }

    private static double number(AnimationProgramRuntime.Snapshot snapshot, String name) {
        var value = snapshot.variables().get(name);
        return value == null ? 0.0 : value.number();
    }

    private static String poseHex(AnimationProgramRuntime.Snapshot snapshot, AnimationProgramPlan plan, int index) {
        Float value = snapshot.poses().get(plan.poseExpressions().get(index));
        return value == null ? "absent" : hex((double) value);
    }

    private static String hex(double value) {
        return Double.toHexString(value);
    }

    private static String document(AnimationProgramPlan plan, List<String> rows) {
        StringBuilder json = new StringBuilder(rows.size() * 110);
        json.append("{\n");
        json.append("  \"format\": \"spm-core/program-golden-trace/1\",\n");
        json.append("  \"purpose\": \"Kernel fixed point for AnimationProgramRuntime. The M5 host shell must replay "
                + "this script and produce the same numbers bit for bit; a difference is an equivalence failure, "
                + "not a rounding tolerance.\",\n");
        json.append("  \"plan\": {\n");
        json.append("    \"period\": \"").append(hex(plan.period())).append("\",\n");
        json.append("    \"inputs\": [\"sample\"],\n");
        json.append("    \"times\": [\"life_time\"],\n");
        json.append("    \"reads\": [\"accum\"],\n");
        json.append("    \"writes\": [\"accum\", \"phase\"],\n");
        json.append("    \"statements\": [\"v.accum=v.accum*0.75+q.sample;v.phase=q.life_time;\"],\n");
        json.append("    \"poses\": [\"v.accum*2\", \"720+v.phase\"]\n");
        json.append("  },\n");
        json.append("  \"script\": [\n");
        json.append("    \"frames 0..999 at 60 Hz, inputs recorded at 20 Hz as ((tick*37) % 19) * 0.0625 - 0.5\",\n");
        json.append("    \"three late frames repeating the last accepted time\",\n");
        json.append("    \"one rewind to t=0\",\n");
        json.append("    \"one non-finite observation at 16.700 (NaN), then the normal cadence\",\n");
        json.append("    \"a 100 second pause resumed at 116.800\",\n");
        json.append("    \"lifeOffset becomes 2.5 at 116.850 (seek)\"\n");
        json.append("  ],\n");
        json.append("  \"columns\": [\"step\", \"time\", \"accum\", \"phase\", \"pose:accum*2\", \"pose:720+life_time\", "
                + "\"recovery\"],\n");
        json.append("  \"steps\": [\n");
        json.append(String.join(",\n", rows)).append("\n");
        json.append("  ]\n");
        json.append("}");
        return json.toString();
    }

    private static AnimationProgramPlan plan() {
        return new AnimationProgramPlan("golden/animation", "animation", PERIOD,
                List.of(MolangProgram.compile("v.accum=v.accum*0.75+q.sample;v.phase=q.life_time;")),
                Set.of("accum"),
                Set.of("accum", "phase"),
                Set.of(),
                Map.of("sample", "sample"),
                Map.of("life_time", "life_time"),
                List.of(MolangProgram.compile("v.accum*2"), MolangProgram.compile("720+v.phase")),
                AnimationProgramPlan.Phase.TIMELINE_START,
                AnimationProgramPlan.Recovery.REBUILD_PHYSICS_AND_OVERWRITE);
    }
}
