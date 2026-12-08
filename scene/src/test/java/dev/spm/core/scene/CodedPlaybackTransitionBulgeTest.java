package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.api.Skeleton;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Reproduces the host-reported "+0.5 rad arm bump" that appears the moment a coded member gets a
 * non-zero beginning transition. The reported steady-state arm poses of the affected slots are nearly
 * equal (idle 0.7 rad vs walk 0.6 rad), so a correct cross-fade cannot leave the interval spanned by
 * the two endpoints; anything outside it is the artifact.
 *
 * <p>Everything here is pure numbers: a {@link PoseAnimationLibrary} with clips that differ only in
 * the arm X channel, a {@link CodedPoseMixer} as the anchor source and real {@link CodedPlayback}
 * members driven through the same pulse order {@link CodedAnimationCollection} uses
 * ({@code beginPulse} -> {@code select} -> {@code sample} -> {@code mix}).</p>
 */
class CodedPlaybackTransitionBulgeTest {
    private static final int BONES = 2;
    private static final int ARM = 1;
    private static final int ARM_X = ARM * 3;
    private static final double DEGREES = 180.0 / Math.PI;

    private static ScriptBudget budget() {
        return new ScriptBudget(1_000_000, 256, new CancellationToken());
    }

    /** arm X delta of a clip is {@code -authoredDegrees * PI/180}. */
    private static double authored(double deltaRadians) {
        return -deltaRadians * DEGREES;
    }

    private static PoseAnimationLibrary library() {
        Skeleton skeleton = new Skeleton(List.of("root", "right_arm"), new int[]{-1, 0}, new float[6]);
        Map<String, JsonValue> clips = new LinkedHashMap<>();
        clips.put("idle", clip(authored(0.7)));
        clips.put("walk", clip(authored(0.6)));
        clips.put("layer", clip(authored(0.5)));
        clips.put("layer2", clip(authored(0.55)));
        return PoseAnimationLibrary.decode(PoseControllerTest.obj("animations", new JsonObject(clips)),
                skeleton, budget());
    }

    private static JsonObject clip(double degrees) {
        JsonObject rotation = PoseControllerTest.obj("rotation", List.of(degrees, 0, 0));
        JsonObject bone = PoseControllerTest.obj("right_arm", rotation);
        return PoseControllerTest.obj("animation_length", 1, "loop", true, "bones", bone);
    }

    /** Mirrors {@code CodedAnimationCollection.pulse} for a set of host-driven members. */
    private static final class Rig {
        private final CodedPoseMixer mixer;
        private final List<CodedPlayback> members = new ArrayList<>();
        private final Map<String, Integer> slots = new LinkedHashMap<>();
        private final StringBuilder trace = new StringBuilder();
        private long step;

        Rig(BonePose bind) {
            this.mixer = new CodedPoseMixer(bind);
        }

        void add(String name, boolean additive, double transitionTicks, PoseAnimationLibrary library, BonePose bind) {
            slots.put(name, members.size());
            members.add(new CodedPlayback(library, bind.boneCount(), transitionTicks, additive, bind, null));
        }

        /** Runs one 60 Hz pulse and returns the published arm X angle in radians. */
        double pulse(Map<String, CodedControllerCommand> commands) {
            return pulse(commands, member -> { });
        }

        double pulse(Map<String, CodedControllerCommand> commands, java.util.function.Consumer<CodedPlayback> afterSelect) {
            mixer.beginPulse();
            ScriptBudget budget = budget();
            MolangContext context = new MolangContext(Map.of(), Map.of(), Map.of(), budget);
            for (Map.Entry<String, Integer> slot : slots.entrySet()) {
                CodedPlayback member = members.get(slot.getValue());
                member.pulseStep = step;
                member.anchorSource = mixer;
                CodedControllerCommand command = commands.get(slot.getKey());
                CodedPlayDecision decision = CodedPlayDecision.CONTINUE;
                try {
                    if (command != null) {
                        if (command.resetPlayback()) member.resetPlayback();
                        if (command.reload()) member.reload();
                        if (command.transitionTicks() >= 0) member.transition(command.transitionTicks());
                        member.speed(command.speed());
                        if (!command.animation().isEmpty()) member.select(command.animation(), command.loopMode());
                        decision = command.decision();
                    }
                    afterSelect.accept(member);
                } finally {
                    member.anchorSource = null;
                }
                member.sample(step, decision, context, BONES, false);
            }
            mixer.mix(members, step, budget);
            float[] rotations = mixer.pose().rotations();
            double armX = rotations[ARM_X];
            trace.append(String.format("step=%d armX=%+.6f y=%+.6f z=%+.6f phases=%s%n",
                    step, armX, rotations[ARM_X + 1], rotations[ARM_X + 2], phases()));
            step++;
            return armX;
        }

        private String phases() {
            StringBuilder text = new StringBuilder();
            for (String name : slots.keySet()) {
                text.append(name).append(':').append(members.get(slots.get(name)).phase).append(' ');
            }
            return text.toString().trim();
        }

        long step() {
            return step;
        }

        float[][] anchor() {
            return mixer.relativeAnchorArrays();
        }

        String trace() {
            return trace.toString();
        }
    }

    private static Map<String, CodedControllerCommand> commands(String main, double mainTicks, String layer, double layerTicks) {
        Map<String, CodedControllerCommand> map = new LinkedHashMap<>();
        map.put("player.main", CodedControllerCommand.play(main, CodedLoopMode.CLIP_DEFAULT, mainTicks));
        if (layer != null) {
            map.put("player.parallel", CodedControllerCommand.play(layer, CodedLoopMode.CLIP_DEFAULT, layerTicks));
        }
        return map;
    }

    @Test
    void singleMemberCrossFadeStaysInsideTheEndpointInterval() {
        BonePose bind = BonePose.identity(BONES);
        Rig rig = new Rig(bind);
        rig.add("player.main", false, 0, library(), bind);
        double idle = 0;
        for (int i = 0; i < 20; i++) {
            idle = rig.pulse(commands("idle", 0, null, 0));
        }
        long switchStep = rig.step();
        List<Double> frames = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            frames.add(rig.pulse(commands("walk", 10, null, 0)));
        }
        assertEquals(0.6, frames.get(frames.size() - 1), 1e-4, "the walk endpoint must settle at 0.6 rad");
        String observed = rig.trace();
        System.out.println("[single member] idle=" + idle + "\n" + observed);
        assertInside(frames, idle, frames.get(frames.size() - 1), switchStep, observed);
    }

    @Test
    void anchorSnapshotIsThePoseThatWasOnScreen() {
        BonePose bind = BonePose.identity(BONES);
        Rig rig = new Rig(bind);
        rig.add("player.main", false, 0, library(), bind);
        for (int i = 0; i < 20; i++) {
            rig.pulse(commands("idle", 0, null, 0));
        }
        double onScreen = rig.pulse(commands("idle", 0, null, 0));
        float[][] anchor = rig.anchor();
        System.out.println("[anchor] onScreen=" + onScreen + " anchor=" + anchor[0][ARM_X]);
        assertEquals(onScreen, anchor[0][ARM_X], 1e-5, "anchor must be the arm pose that was published");
    }

    @Test
    void additiveLayerIsCountedTwiceWhileTheMainTransitionRamps() {
        BonePose bind = BonePose.identity(BONES);
        PoseAnimationLibrary library = library();
        Rig rig = new Rig(bind);
        rig.add("player.main", false, 0, library, bind);
        rig.add("player.parallel", true, 0, library, bind);
        double idle = 0;
        for (int i = 0; i < 20; i++) {
            idle = rig.pulse(commands("idle", 0, "layer", 0));
        }
        assertEquals(1.2, idle, 1e-4, "steady state is main 0.7 plus the additive layer 0.5");
        long switchStep = rig.step();
        List<Double> frames = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            frames.add(rig.pulse(commands("walk", 10, "layer", 0)));
        }
        double settled = frames.get(frames.size() - 1);
        assertEquals(1.1, settled, 1e-4, "the settled pose is main 0.6 plus the additive layer 0.5");
        String observed = rig.trace();
        System.out.println("[additive layer] idle=" + idle + " settled=" + settled + "\n" + observed);
        assertInside(frames, idle, settled, switchStep, observed);
    }

    @Test
    void withTheHistoricalZeroTickCutTheSameLayerStackDoesNotJump() {
        BonePose bind = BonePose.identity(BONES);
        PoseAnimationLibrary library = library();
        Rig rig = new Rig(bind);
        rig.add("player.main", false, 0, library, bind);
        rig.add("player.parallel", true, 0, library, bind);
        double idle = 0;
        for (int i = 0; i < 20; i++) {
            idle = rig.pulse(commands("idle", 0, "layer", 0));
        }
        long switchStep = rig.step();
        List<Double> frames = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            frames.add(rig.pulse(commands("walk", 0, "layer", 0)));
        }
        String observed = rig.trace();
        System.out.println("[0 tick cut] idle=" + idle + "\n" + observed);
        assertInside(frames, idle, frames.get(frames.size() - 1), switchStep, observed);
    }

    /**
     * Emulates the proposed fix at the only line that matters: the from-pose is this member's own
     * last contribution instead of the whole published pose, then the real {@code sample()} /
     * {@code mix()} path runs untouched.
     */
    @Test
    void anchoringOnTheMembersOwnContributionRemovesTheBump() {
        BonePose bind = BonePose.identity(BONES);
        PoseAnimationLibrary library = library();
        Rig rig = new Rig(bind);
        rig.add("player.main", false, 0, library, bind);
        rig.add("player.parallel", true, 0, library, bind);
        double idle = 0;
        for (int i = 0; i < 20; i++) {
            idle = rig.pulse(commands("idle", 0, "layer", 0));
        }
        long switchStep = rig.step();
        List<Double> frames = new ArrayList<>();
        frames.add(rig.pulse(commands("walk", 10, "layer", 0), member -> {
            float[][] own = ownContribution(member, BONES * 3);
            member.transFromRot = own[0];
            member.transFromPos = own[1];
            member.transFromScale = own[2];
        }));
        for (int i = 0; i < 39; i++) {
            frames.add(rig.pulse(commands("walk", 10, "layer", 0)));
        }
        double settled = frames.get(frames.size() - 1);
        assertEquals(1.1, settled, 1e-4, "the settled pose is main 0.6 plus the additive layer 0.5");
        String observed = rig.trace();
        System.out.println("[own-contribution anchor] idle=" + idle + " settled=" + settled + "\n" + observed);
        assertInside(frames, idle, settled, switchStep, observed);
    }

    /** Dense expansion of what this member itself contributed on the previous pulse. */
    private static float[][] ownContribution(CodedPlayback member, int components) {
        float[] rot = new float[components];
        float[] pos = new float[components];
        float[] scale = new float[components];
        java.util.Arrays.fill(scale, 1f);
        if (member.sparse != null) {
            PoseAnimationLibrary.SparseSample sparse = member.sparse;
            for (int k = 0; k < sparse.boneIndices.length; k++) {
                int offset = sparse.boneIndices[k] * 3;
                int kOff = k * 3;
                byte channels = sparse.channels[k];
                if ((channels & PoseAnimationLibrary.SparseSample.HAS_ROT) != 0) {
                    rot[offset] = sparse.rotations[kOff];
                    rot[offset + 1] = sparse.rotations[kOff + 1];
                    rot[offset + 2] = sparse.rotations[kOff + 2];
                }
                if ((channels & PoseAnimationLibrary.SparseSample.HAS_POS) != 0) {
                    pos[offset] = sparse.translations[kOff];
                    pos[offset + 1] = sparse.translations[kOff + 1];
                    pos[offset + 2] = sparse.translations[kOff + 2];
                }
                if ((channels & PoseAnimationLibrary.SparseSample.HAS_SCALE) != 0) {
                    scale[offset] = sparse.scales[kOff];
                    scale[offset + 1] = sparse.scales[kOff + 1];
                    scale[offset + 2] = sparse.scales[kOff + 2];
                }
            }
            return new float[][]{rot, pos, scale};
        }
        System.arraycopy(member.contribRot, 0, rot, 0, components);
        System.arraycopy(member.contribPos, 0, pos, 0, components);
        System.arraycopy(member.contribScale, 0, scale, 0, components);
        return new float[][]{rot, pos, scale};
    }

    /**
     * Production configures {@code main} and {@code parallel} with the same transition length, so both
     * capture the same published pose in the same pulse. The prediction of the attribution model is
     * exactly {@code idle + (idle + layer)} = 2.4 rad on the first transitioning frame.
     */
    @Test
    void bothSlotsTransitioningCompoundTheDoubleCount() {
        BonePose bind = BonePose.identity(BONES);
        PoseAnimationLibrary library = library();
        Rig rig = new Rig(bind);
        rig.add("player.main", false, 0, library, bind);
        rig.add("player.parallel", true, 0, library, bind);
        for (int i = 0; i < 20; i++) {
            rig.pulse(commands("idle", 0, "layer", 0));
        }
        long switchStep = rig.step();
        List<Double> frames = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            frames.add(rig.pulse(commands("walk", 10, "layer2", 10)));
        }
        double settled = frames.get(frames.size() - 1);
        assertEquals(1.15, settled, 1e-4, "the settled pose is main 0.6 plus the additive layer 0.55");
        String observed = rig.trace();
        System.out.println("[both slots transitioning] first frame=" + frames.get(0) + "\n" + observed);
        assertInside(frames, 1.2, settled, switchStep, observed);
    }

    @Test
    void fixedAnchoringHandlesBothSlotsTransitioning() {
        BonePose bind = BonePose.identity(BONES);
        PoseAnimationLibrary library = library();
        Rig rig = new Rig(bind);
        rig.add("player.main", false, 0, library, bind);
        rig.add("player.parallel", true, 0, library, bind);
        for (int i = 0; i < 20; i++) {
            rig.pulse(commands("idle", 0, "layer", 0));
        }
        long switchStep = rig.step();
        List<Double> frames = new ArrayList<>();
        frames.add(rig.pulse(commands("walk", 10, "layer2", 10), member -> {
            float[][] own = ownContribution(member, BONES * 3);
            member.transFromRot = own[0];
            member.transFromPos = own[1];
            member.transFromScale = own[2];
        }));
        for (int i = 0; i < 39; i++) {
            frames.add(rig.pulse(commands("walk", 10, "layer2", 10)));
        }
        double settled = frames.get(frames.size() - 1);
        String observed = rig.trace();
        System.out.println("[both slots, own-contribution anchor] first frame=" + frames.get(0) + "\n" + observed);
        assertInside(frames, 1.2, settled, switchStep, observed);
    }


    /**
     * Characterises {@link PoseRotation#blend}: it is a quaternion nlerp with a shortest-arc sign flip,
     * then a canonical ZYX re-decomposition - not a per-axis shortest-path wrap (that is {@code axes}).
     *
     * <p>The re-decomposition returns the flipped branch for {@code |pitch| > PI/2}. That branch is the
     * same rotation but not the same component triple, so the linear {@code bind + delta} convention
     * cannot survive it: the second case below used to come back as
     * {@code [PI, PI-2.0, PI]} for two identical inputs. {@code blend} now picks the branch nearest the
     * start components, so the identical-input case returns its input, and only the single-axis
     * linear midpoint (which never reaches the branch flip) is left as a cross-fade invariant.</p>
     */
    @Test
    void characterizesTheEulerBranchAlignmentInsideTheQuaternionBlend() {
        float[] out = new float[3];
        PoseRotation.blend(new float[]{0.7f, 0f, 0f}, new float[]{0.6f, 0f, 0f}, 0, 0.5, out);
        System.out.println("[blend] (0.7,0,0)->(0.6,0,0) at 0.5 = " + java.util.Arrays.toString(out));
        assertEquals(0.65f, out[0], 1e-6f, "single-axis cross-fade is the linear midpoint");
        assertEquals(0f, out[1], 1e-6f);
        assertEquals(0f, out[2], 1e-6f);

        PoseRotation.blend(new float[]{0f, 2.0f, 0f}, new float[]{0f, 2.0f, 0f}, 0, 0.5, out);
        System.out.println("[blend] identical (0,2.0,0) at 0.5 = " + java.util.Arrays.toString(out));
        assertEquals(0f, out[0], 1e-5f, "identical inputs must come back on the branch they started on");
        assertEquals(2.0f, out[1], 1e-5f);
        assertEquals(0f, out[2], 1e-5f);
    }
    private static void assertInside(List<Double> frames, double from, double to, long switchStep, String observed) {
        double low = Math.min(from, to);
        double high = Math.max(from, to);
        double worstExcess = 0;
        double worstValue = from;
        long worstStep = -1;
        for (int i = 0; i < frames.size(); i++) {
            double value = frames.get(i);
            double excess = Math.max(value - high, low - value);
            if (excess > worstExcess) {
                worstExcess = excess;
                worstValue = value;
                worstStep = switchStep + i;
            }
        }
        assertTrue(worstExcess <= 1e-3, "arm X left the endpoint interval [" + low + "," + high
                + "]; switch step=" + switchStep + " worst frame step=" + worstStep
                + " armX=" + worstValue + " excess=" + worstExcess + " rad\n" + observed);
    }
}
