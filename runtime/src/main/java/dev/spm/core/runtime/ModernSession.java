package dev.spm.core.runtime;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernAnimation;
import dev.spm.core.format.cpm.ModernAnimation.*;
import java.util.*;

/**
 * Per-instance Modern (tom5454 CPM) animation session. Values are evaluated against the authored
 * bind pose in a local buffer and committed only when every enabled trigger succeeded; a failure
 * keeps the previous complete frame. One instance owns its own timing and state.
 */
public final class ModernSession implements AutoCloseable {
    public record Frame(BonePose pose) {}

    private final ModelAsset.Lease lease;
    private final ResourceBudget.Reservation credits;
    private final Registry registry;
    private final Skeleton rig;
    private final BonePose authored;
    private final Map<String,Integer> boneNames = new HashMap<>();
    private final Map<Integer,Integer> cubeBones = new HashMap<>();
    private final boolean[] canRecolor;
    private Frame frame;
    private long lastTick = Long.MIN_VALUE;
    private boolean closed;

    public ModernSession(ModelAsset asset, ResourceBudget budget) {
        lease = asset.acquire();
        try {
            var doc = lease.document();
            if (!doc.sourceFormat().equals("cpm-modern"))
                throw new IllegalArgumentException("Expected Modern");
            if (!(doc.metadata().get("animations") instanceof JsonObject animations))
                throw new IllegalArgumentException("Modern model has no animation metadata");
            registry = ModernAnimation.parse(animations);
            rig = doc.skeleton();
            for (int i = 0; i < rig.boneCount(); i++) boneNames.put(rig.names().get(i), i);
            // Binary and project adapters name one bone per cube; upstream cube ids start at 10.
            for (int id = 10; id < 10 + 4096; id++) {
                Integer bone = boneNames.get("cube/" + (id - 10));
                if (bone == null) break;
                cubeBones.put(id, bone);
            }
            canRecolor = new boolean[rig.boneCount()];
            authored = doc.bindPose();
            long charge = 4096L + rig.boneCount() * 512L + registry.animations().size() * 256L;
            credits = budget.reserve(charge);
            try { frame = new Frame(authored); }
            catch (RuntimeException | Error e) { credits.close(); throw e; }
        } catch (RuntimeException | Error e) { lease.close(); throw e; }
    }

    public int boneCount() { return rig.boneCount(); }
    public String profile() { return registry.profile(); }

    /** Keeps a cube eligible for recolouring; upstream ignores colour channels without this mark. */
    public synchronized void allowRecolor(int cubeId, boolean allowed) {
        Integer bone = cubeBones.get(cubeId);
        if (bone != null) canRecolor[bone] = allowed;
    }

    private record Play(Animation animation, Trigger trigger) {}

    public synchronized Frame sample(long tick, double partial, Map<String,Double> inputs, CancellationToken token) {
        if (closed) throw new IllegalStateException("Session closed");
        if (!Double.isFinite(partial) || partial < 0 || partial > 1 || tick < lastTick)
            throw new IllegalArgumentException("Invalid sample time");
        token.check();
        var in = inputs == null ? Map.<String,Double>of() : inputs;
        double millis = (tick + partial) * 50.0;
        var poses = collectPoses(in, millis);
        var playing = new ArrayList<Play>();
        for (var trigger : registry.triggers()) {
            if (trigger.kind().equals("builtin")) {
                if (trigger.pose() != null && poses.contains(trigger.pose()))
                    addAnimations(playing, trigger);
            } else if (trigger.kind().equals("named")) {
                if (canPlayNamed(trigger, in, poses)) addAnimations(playing, trigger);
            } else if (trigger.kind().equals("parameter")) {
                if (canPlayParameter(trigger, in)) addAnimations(playing, trigger);
            }
        }
        playing.sort(Comparator.comparingInt(p -> p.animation.priority()));
        int n = rig.boneCount();
        float[] rotations = authored.rotations(), translations = authored.translations(), scales = authored.scales();
        boolean[] hidden = authored.ownHidden().clone(), children = authored.childrenHidden().clone();
        int[] glow = authored.glow().clone(), colors = authored.colorsRgba().clone();
        for (var play : playing) {
            token.check();
            var animation = play.animation();
            if (animation.duration() <= 0) throw new IllegalArgumentException("Invalid Modern animation duration");
            double step = millis % animation.duration() / animation.duration();
            // upstream Animation.animate: float step = millis % duration / duration * frames (in curve)
            applyAnimation(animation, step, rotations, translations, scales, hidden, colors, n);
        }
        var pose = new BonePose(rotations, translations, scales, hidden, children, glow, colors);
        frame = new Frame(pose);
        lastTick = tick;
        return frame;
    }

    private void addAnimations(List<Play> playing, Trigger trigger) {
        for (var animation : registry.animations()) {
            if (animation.trigger() == trigger.id()) playing.add(new Play(animation, trigger));
        }
    }

    private void applyAnimation(Animation animation, double step, float[] rotations, float[] translations,
                                float[] scales, boolean[] hidden, int[] colors, int n) {
        var byCube = new LinkedHashMap<Integer,List<Channel>>();
        for (var channel : animation.channels()) byCube.computeIfAbsent(channel.cube(), k -> new ArrayList<>()).add(channel);
        for (var entry : byCube.entrySet()) {
            Integer boneIndex = cubeBones.get(entry.getKey());
            if (boneIndex == null) continue;
            var channels = entry.getValue();
            boolean additive = animation.additive();
            Channel px = null, py = null, pz = null, rx = null, ry = null, rz = null,
                    cr = null, cg = null, cb = null, sx = null, sy = null, sz = null, vis = null;
            for (var c : channels) switch (c.name()) {
                case "posX" -> px = c; case "posY" -> py = c; case "posZ" -> pz = c;
                case "rotX" -> rx = c; case "rotY" -> ry = c; case "rotZ" -> rz = c;
                case "colorR" -> cr = c; case "colorG" -> cg = c; case "colorB" -> cb = c;
                case "scaleX" -> sx = c; case "scaleY" -> sy = c; case "scaleZ" -> sz = c;
                case "visible" -> vis = c;
            }
            if (vis != null && (vis.curve().frames() != null || vis.curve().flags() != null)) {
                hidden[boneIndex] = vis.curve().evaluate((float) step) <= 0.5;
            }
            // A float triad only produces a driver when at least one of its three channels has frames.
            if (hasCurve(px, py, pz)) {
                double x = value(px, step, 0), y = value(py, step, 0), z = value(pz, step, 0);
                for (int axis = 0; axis < 3; axis++) {
                    double delta = (axis == 0 ? -x : axis == 1 ? y : z) / 16.0;
                    int k = boneIndex * 3 + axis;
                    translations[k] = (float) (additive ? translations[k] + delta : delta);
                }
            }
            if (hasCurve(rx, ry, rz)) {
                double x = value(rx, step, 0), y = value(ry, step, 0), z = value(rz, step, 0);
                double[] delta = { x, y, z };
                for (int axis = 0; axis < 3; axis++) {
                    int k = boneIndex * 3 + axis;
                    rotations[k] = (float) (additive ? rotations[k] + delta[axis] : delta[axis]);
                }
            }
            if (hasCurve(cr, cg, cb) && canRecolor[boneIndex]) {
                int r = clamp255(value(cr, step, 0)), g = clamp255(value(cg, step, 0)), b = clamp255(value(cb, step, 0));
                colors[boneIndex] = 0xff000000 | (b << 16) | (g << 8) | r;
            }
            if (hasCurve(sx, sy, sz)) {
                double[] v = { value(sx, step, 0), value(sy, step, 0), value(sz, step, 0) };
                for (int axis = 0; axis < 3; axis++) {
                    if (v[axis] == 0) continue; // upstream RenderedCube.setRenderScale ignores zero components
                    int k = boneIndex * 3 + axis;
                    scales[k] = (float) (additive ? scales[k] * v[axis] : v[axis]);
                }
            }
        }
    }

    private static boolean hasCurve(Channel a, Channel b, Channel c) {
        return frames(a) || frames(b) || frames(c);
    }
    private static boolean frames(Channel c) {
        return c != null && (c.curve().frames() != null || c.curve().flags() != null);
    }
    private static double value(Channel c, double step, double fallback) {
        return c == null || !frames(c) ? fallback : c.curve().evaluate((float) step);
    }
    private static int clamp255(double v) { return (int) Math.max(0, Math.min(255, Math.round(v))); }

    private boolean canPlayNamed(Trigger trigger, Map<String,Double> in, Set<String> poses) {
        String type = trigger.animationType() == null ? "" : trigger.animationType();
        return switch (type) {
            case "GESTURE" -> in.containsKey("gesture") && (int) (double) in.get("gesture") == trigger.value();
            case "LAYER" -> trigger.parameter() >= 0 && layerValue(in, trigger.parameter()) >= 0
                    && (trigger.bitMask() ? (layerValue(in, trigger.parameter()) & trigger.value()) == trigger.value()
                                          : layerValue(in, trigger.parameter()) == trigger.value());
            case "VALUE_LAYER" -> true;
            case "CUSTOM_POSE" -> poses.contains("CUSTOM:" + trigger.value());
            default -> false;
        };
    }
    private static int layerValue(Map<String,Double> in, int parameter) {
        Double v = in.get("layer." + parameter);
        return v == null ? -1 : (int) (double) v;
    }
    private boolean canPlayParameter(Trigger trigger, Map<String,Double> in) {
        int v = layerValue(in, trigger.parameter());
        if (v < 0) v = 0;
        return trigger.bitMask() ? (v & trigger.value()) == trigger.value() : v == trigger.value();
    }

    private Set<String> collectPoses(Map<String,Double> in, double millis) {
        var poses = new LinkedHashSet<String>();
        poses.add("GLOBAL");
        poses.add(mainPose(in));
        if (flag(in, "hurtTime")) poses.add("HURT");
        if (flag(in, "isBurning")) poses.add("ON_FIRE");
        if (flag(in, "isFreezing")) poses.add("FREEZING");
        if (flag(in, "inGui")) poses.add("IN_GUI");
        if (flag(in, "firstPersonMod")) poses.add("FIRST_PERSON_MOD");
        if (flag(in, "voiceMuted")) poses.add("VOICE_MUTED");
        if (flag(in, "invisible")) poses.add("INVISIBLE");
        return poses;
    }

    private static String mainPose(Map<String,Double> in) {
        if (flag(in, "sleeping")) return "SLEEPING";
        if (flag(in, "dying")) return "DYING";
        if (flag(in, "elytraFlying")) return "FLYING";
        if (flag(in, "tridentSpin")) return "TRIDENT_SPIN";
        if (number(in, "falling") > 4) return "FALLING";
        if (flag(in, "riding")) return "RIDING";
        if (flag(in, "creativeFlying")) return "CREATIVE_FLYING";
        if (flag(in, "swimming")) return "SWIMMING";
        if (flag(in, "sneaking"))
            return (Math.abs(number(in, "moveAmountX")) > 0 || Math.abs(number(in, "moveAmountZ")) > 0) ? "SNEAKING" : "SNEAKING";
        if (flag(in, "sprinting")) return "RUNNING";
        if (Math.abs(number(in, "moveAmountX")) > 0 || Math.abs(number(in, "moveAmountZ")) > 0) return "WALKING";
        return "STANDING";
    }
    private static boolean flag(Map<String,Double> in, String key) { return number(in, key) != 0; }
    private static double number(Map<String,Double> in, String key) {
        Double v = in.get(key);
        return v == null ? 0 : v;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        frame = null;
        credits.close();
        lease.close();
    }
}
