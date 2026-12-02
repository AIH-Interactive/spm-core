package dev.spm.core.format.bbmodel;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonNumber;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import dev.spm.core.scene.MolangContext;
import dev.spm.core.scene.MolangProgram;
import dev.spm.core.scene.ScriptBudget;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Host-neutral evaluator for the Blockbench animation clips a {@link ModelDocument} archives.
 *
 * <p>A plain {@code .bbmodel} project keeps its {@code animations} array verbatim in
 * {@link ModelDocument#metadata()}; this class turns that archive into clips keyed by animation name
 * and samples them into the same local channels {@link dev.spm.core.api.BonePose} holds. A Host
 * therefore never parses Blockbench animation JSON itself: it compiles once per document and calls
 * {@link #sample(String, double, float[], float[], float[])} per frame.
 *
 * <p>Two authored shapes are accepted, because both occur in practice:
 * <ul>
 *   <li>Blockbench's own animator form, where each channel is an object keyed by its time in seconds
 *       ({@code "0.5": [0,0,90]} or {@code "0.5": {"post": [0,0,90], "lerp_mode": "catmullrom"}}), and
 *       a component may be a Molang expression string;</li>
 *   <li>the flattened {@code keyframes} array form some exporters emit
 *       ({@code {"channel": "rotation", "time": 0.5, "data_points": [{"x": 0, "y": 0, "z": 90}]}}).</li>
 * </ul>
 *
 * <p>Sampling semantics match the Figura runtime that shipped before this class existed, so a Host
 * can move between them without a behavioural change: rotation values are degrees converted to
 * radians and applied additively, position values are Blockbench pixels divided by 16, scale values
 * multiply, and {@code override: true} replaces instead of adding. Interpolation is linear unless a
 * key says {@code step} or {@code catmullrom}.
 *
 * <p>Everything here is immutable and safe to share: {@link #sample} writes only the caller's arrays,
 * and Molang evaluation is charged to the {@link ScriptBudget} passed at compile time.
 */
public final class BbmodelAnimationLibrary {
    /** Loop behaviour as Blockbench names it: {@code once}, {@code loop} or {@code hold}. */
    public enum Loop { ONCE, LOOP, HOLD }
    /** One authored sound or particle cue, in animation-local seconds. */
    public record Cue(double timeSeconds, String name) {
        public Cue {
            if (!Double.isFinite(timeSeconds) || timeSeconds < 0) throw new IllegalArgumentException("Invalid cue time");
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Blank cue name");
        }
    }
    /**
     * One compiled clip. {@code lengthSeconds} is the longer of the authored
     * {@code animation_length} and the last authored key, so a clip whose length field is missing
     * still plays all of its keys.
     */
    public record Clip(String name, double lengthSeconds, Loop loop, boolean override,
                       String animTimeUpdate, double startDelaySeconds, double blendWeight,
                       List<Cue> soundEffects, List<Cue> particleEffects) {
        public Clip {
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Blank clip name");
            if (!Double.isFinite(lengthSeconds) || lengthSeconds < 0) throw new IllegalArgumentException("Invalid clip length");
            Objects.requireNonNull(loop);
            soundEffects = List.copyOf(soundEffects);
            particleEffects = List.copyOf(particleEffects);
        }
    }

    private enum Interp { LINEAR, STEP, CATMULL_ROM }

    private record Scalar(double constant, MolangProgram program) {
        static Scalar constant(double value) { return new Scalar(value, null); }
        double eval(double animTime, ScriptBudget budget) {
            if (program == null) return constant;
            var context = new MolangContext(Map.of("anim_time", animTime), Map.of(), Map.of(), budget);
            return program.evaluate(context);
        }
    }
    private record Key(double time, Interp interp, Scalar x, Scalar y, Scalar z) {}
    private record Track(int boneIndex, List<Key> rotation, List<Key> position, List<Key> scale) {}
    private record Compiled(Clip clip, List<Track> tracks) {}

    private final Map<String, Compiled> clips;
    private final ScriptBudget budget;
    private final int boneCount;

    private BbmodelAnimationLibrary(Map<String, Compiled> clips, ScriptBudget budget, int boneCount) {
        this.clips = clips;
        this.budget = budget;
        this.boneCount = boneCount;
    }

    /**
     * Compiles every animation archived in {@code document.metadata()}.
     *
     * <p>A document without an {@code animations} array compiles to an empty library rather than
     * failing: a static model is a valid model. Animators whose name matches no bone are dropped,
     * which is what a Host rendering this skeleton can act on; sound and particle cues are kept
     * regardless, because they do not address a bone.
     */
    public static BbmodelAnimationLibrary compile(ModelDocument document, ScriptBudget budget) {
        Objects.requireNonNull(document);
        Objects.requireNonNull(budget);
        var boneIndexByName = new HashMap<String, Integer>();
        var names = document.skeleton().names();
        for (int i = 0; i < names.size(); i++) boneIndexByName.put(names.get(i), i);
        var compiled = new LinkedHashMap<String, Compiled>();
        JsonValue raw = document.metadata().get("animations");
        if (raw instanceof JsonArray array) {
            for (JsonValue element : array.values()) {
                if (!(element instanceof JsonObject animation)) continue;
                String name = string(animation.values().get("name"), "animation_" + compiled.size());
                if (compiled.containsKey(name)) continue;
                compiled.put(name, compileOne(name, animation, boneIndexByName));
            }
        }
        return new BbmodelAnimationLibrary(java.util.Collections.unmodifiableMap(compiled), budget, names.size());
    }
    /**
     * Compiles with an effectively unlimited step budget.
     *
     * <p>Use this when the caller has no shared budget of its own. A caller that evaluates many
     * animations per frame should pass its own {@link ScriptBudget} instead so Molang work stays
     * charged to one request.
     */
    public static BbmodelAnimationLibrary compile(ModelDocument document) {
        return compile(document, new ScriptBudget(Long.MAX_VALUE, 64, new CancellationToken()));
    }

    /** Animation names in authored order. */
    public List<String> names() {
        return clips.keySet().stream().toList();
    }
    public int clipCount() { return clips.size(); }
    public boolean contains(String name) { return clips.containsKey(Objects.requireNonNull(name)); }
    /**
     * Metadata of one clip.
     *
     * @throws IllegalArgumentException when no clip has that name
     */
    public Clip clip(String name) { return compiled(name).clip(); }
    /** Authored length in seconds, already widened to the last key when that is later. */
    public double lengthSeconds(String name) { return compiled(name).clip().lengthSeconds(); }
    /** Authored loop behaviour. */
    public Loop loop(String name) { return compiled(name).clip().loop(); }

    /**
     * Applies one clip at {@code seconds} into the caller's local channel arrays.
     *
     * <p>{@code seconds} is animation-local time, not wall time; the clip's loop mode is applied
     * here so a Host that only advances a playhead does not have to reimplement it: {@code LOOP}
     * wraps into {@code [0, length]}, {@code ONCE} and {@code HOLD} clamp. Within the authored range
     * the result is exactly the additive-blend result of the earlier Figura runtime.
     *
     * <p>The arrays are {@code boneCount * 3} entries in array order. Rotations receive radians,
     * translations receive Blockbench pixels divided by 16, and scales multiply the values already
     * present (they start at 1 for a bind pose). Arrays are modified in place and never reallocated.
     *
     * @throws IllegalArgumentException when the clip is unknown or an array has the wrong length
     */
    public void sample(String name, double seconds, float[] rotations, float[] translations, float[] scales) {
        Objects.requireNonNull(rotations);
        Objects.requireNonNull(translations);
        Objects.requireNonNull(scales);
        int components = Math.multiplyExact(boneCount, 3);
        if (rotations.length != components || translations.length != components || scales.length != components) {
            throw new IllegalArgumentException("Pose arrays must hold " + components + " components");
        }
        if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Non-finite animation time");
        var compiled = compiled(name);
        var clip = compiled.clip();
        double time = localTime(clip, seconds);
        for (Track track : compiled.tracks()) {
            budget.step();
            int base = track.boneIndex() * 3;
            if (!track.rotation().isEmpty()) {
                double[] degrees = sampleTrack(track.rotation(), time, 0.0, budget);
                for (int axis = 0; axis < 3; axis++) {
                    float delta = (float) Math.toRadians(degrees[axis]);
                    rotations[base + axis] = clip.override() ? delta : rotations[base + axis] + delta;
                }
            }
            if (!track.position().isEmpty()) {
                double[] pixels = sampleTrack(track.position(), time, 0.0, budget);
                for (int axis = 0; axis < 3; axis++) {
                    float delta = (float) (pixels[axis] / 16.0);
                    translations[base + axis] = clip.override() ? delta : translations[base + axis] + delta;
                }
            }
            if (!track.scale().isEmpty()) {
                double[] factors = sampleTrack(track.scale(), time, 1.0, budget);
                for (int axis = 0; axis < 3; axis++) {
                    scales[base + axis] = clip.override() ? (float) factors[axis] : (float) (scales[base + axis] * factors[axis]);
                }
            }
        }
    }

    private Compiled compiled(String name) {
        Compiled found = clips.get(Objects.requireNonNull(name));
        if (found == null) throw new IllegalArgumentException("Unknown animation clip: " + name);
        return found;
    }
    private static double localTime(Clip clip, double seconds) {
        double length = clip.lengthSeconds();
        if (!(length > 0.0)) return seconds;
        switch (clip.loop()) {
            case LOOP -> {
                if (seconds < 0.0 || seconds > length) {
                    double wrapped = seconds % length;
                    return wrapped < 0.0 ? wrapped + length : wrapped;
                }
                return seconds;
            }
            case ONCE, HOLD -> { return Math.max(0.0, Math.min(length, seconds)); }
        }
        return seconds;
    }

    private static Compiled compileOne(String name, JsonObject animation, Map<String, Integer> boneIndexByName) {
        double authored = number(animation.values().get("animation_length"), number(animation.values().get("length"), 0.0));
        Loop loop = parseLoop(string(animation.values().get("loop"), "once"));
        boolean override = animation.values().get("override") instanceof ModelDocument.JsonBoolean value && value.value();
        String animTimeUpdate = animation.values().get("anim_time_update") instanceof JsonString text ? text.value() : null;
        double startDelay = number(animation.values().get("start_delay"), 0.0);
        double blendWeight = number(animation.values().get("blend_weight"), 1.0);
        var tracks = new ArrayList<Track>();
        var sounds = new ArrayList<Cue>();
        var particles = new ArrayList<Cue>();
        JsonValue rawAnimators = animation.values().get("animators");
        if (rawAnimators instanceof JsonObject animators) {
            for (JsonValue raw : animators.values().values()) {
                if (!(raw instanceof JsonObject animator)) continue;
                collectCues(animator, "sound_effects", sounds);
                collectCues(animator, "particle_effects", particles);
                String boneName = string(animator.values().get("name"), "");
                Integer boneIndex = boneIndexByName.get(boneName);
                if (boneIndex == null) continue;
                var rotation = new ArrayList<Key>();
                var position = new ArrayList<Key>();
                var scale = new ArrayList<Key>();
                if (animator.values().get("keyframes") instanceof JsonArray baked) {
                    readBaked(baked, rotation, position, scale);
                } else {
                    readChannel(animator.values().get("rotation"), 0.0, rotation);
                    readChannel(animator.values().get("position"), 0.0, position);
                    readChannel(animator.values().get("scale"), 1.0, scale);
                }
                if (!rotation.isEmpty() || !position.isEmpty() || !scale.isEmpty()) {
                    tracks.add(new Track(boneIndex, List.copyOf(rotation), List.copyOf(position), List.copyOf(scale)));
                }
            }
        }
        double length = authored;
        for (Track track : tracks) {
            length = Math.max(length, Math.max(lastTime(track.rotation()), Math.max(lastTime(track.position()), lastTime(track.scale()))));
        }
        sounds.sort(Comparator.comparingDouble(Cue::timeSeconds));
        particles.sort(Comparator.comparingDouble(Cue::timeSeconds));
        return new Compiled(new Clip(name, length, loop, override, animTimeUpdate, startDelay, blendWeight,
                List.copyOf(sounds), List.copyOf(particles)), List.copyOf(tracks));
    }

    /** Reads Blockbench's animator channel map: an object keyed by authored time in seconds. */
    private static void readChannel(JsonValue raw, double fallback, List<Key> into) {
        if (!(raw instanceof JsonObject channel)) return;
        for (int index = 0; index < channel.size(); index++) {
            double time;
            try { time = Double.parseDouble(channel.key(index).trim()); }
            catch (NumberFormatException notATime) { continue; }
            if (!Double.isFinite(time) || time < 0) continue;
            JsonValue entry = channel.value(index);
            Interp interp = Interp.LINEAR;
            JsonValue vector = entry;
            if (entry instanceof JsonObject keyframe) {
                interp = parseInterp(string(keyframe.values().get("lerp_mode"), "linear"));
                vector = keyframe.values().get("post");
                if (vector == null) vector = keyframe.values().get("pre");
                if (vector == null) vector = keyframe.values().get("vector");
            }
            var components = scalars(vector, fallback);
            into.add(new Key(time, interp, components[0], components[1], components[2]));
        }
        into.sort(Comparator.comparingDouble(Key::time));
    }
    /** Reads the flattened {@code keyframes} array form some exporters emit. */
    private static void readBaked(JsonArray keyframes, List<Key> rotation, List<Key> position, List<Key> scale) {
        for (JsonValue raw : keyframes.values()) {
            if (!(raw instanceof JsonObject keyframe)) continue;
            String channel = string(keyframe.values().get("channel"), "");
            double time = number(keyframe.values().get("time"), 0.0);
            if (!Double.isFinite(time) || time < 0) continue;
            Interp interp = parseInterp(string(keyframe.values().get("interpolation"), "linear"));
            double fallback = channel.equals("scale") ? 1.0 : 0.0;
            Scalar x = Scalar.constant(fallback), y = Scalar.constant(fallback), z = Scalar.constant(fallback);
            if (keyframe.values().get("data_points") instanceof JsonArray points && !points.values().isEmpty()
                    && points.values().get(0) instanceof JsonObject point) {
                x = scalar(point.values().get("x"), fallback);
                y = scalar(point.values().get("y"), fallback);
                z = scalar(point.values().get("z"), fallback);
            }
            var key = new Key(time, interp, x, y, z);
            switch (channel) {
                case "rotation" -> rotation.add(key);
                case "position" -> position.add(key);
                case "scale" -> scale.add(key);
                default -> { }
            }
        }
        rotation.sort(Comparator.comparingDouble(Key::time));
        position.sort(Comparator.comparingDouble(Key::time));
        scale.sort(Comparator.comparingDouble(Key::time));
    }
    private static void collectCues(JsonObject animator, String field, List<Cue> into) {
        if (!(animator.values().get(field) instanceof JsonObject cues)) return;
        for (int index = 0; index < cues.size(); index++) {
            double time;
            try { time = Double.parseDouble(cues.key(index).trim()); }
            catch (NumberFormatException notATime) { continue; }
            if (!Double.isFinite(time) || time < 0) continue;
            JsonValue entry = cues.value(index);
            String effect = entry instanceof JsonString text ? text.value()
                    : entry instanceof JsonObject object ? string(object.values().get("effect"), "") : "";
            if (!effect.isBlank()) into.add(new Cue(time, effect));
        }
    }

    private static double[] sampleTrack(List<Key> keys, double time, double empty, ScriptBudget budget) {
        if (keys.isEmpty()) return new double[] {empty, empty, empty};
        Key first = keys.get(0);
        if (time <= first.time() || keys.size() == 1) return evaluate(first, time, budget);
        Key last = keys.get(keys.size() - 1);
        if (time >= last.time()) return evaluate(last, time, budget);
        int left = 0;
        for (int index = 0; index < keys.size() - 1; index++) {
            if (keys.get(index + 1).time() >= time) { left = index; break; }
        }
        Key start = keys.get(left), end = keys.get(left + 1);
        double[] from = evaluate(start, time, budget);
        if (start.interp() == Interp.STEP || end.time() == start.time()) return from;
        double[] to = evaluate(end, time, budget);
        double u = (time - start.time()) / (end.time() - start.time());
        if (start.interp() == Interp.CATMULL_ROM || end.interp() == Interp.CATMULL_ROM) {
            double[] before = left > 0 ? evaluate(keys.get(left - 1), time, budget) : from;
            double[] after = left + 2 < keys.size() ? evaluate(keys.get(left + 2), time, budget) : to;
            double u2 = u * u, u3 = u2 * u;
            return new double[] {
                    catmull(before[0], from[0], to[0], after[0], u, u2, u3),
                    catmull(before[1], from[1], to[1], after[1], u, u2, u3),
                    catmull(before[2], from[2], to[2], after[2], u, u2, u3)
            };
        }
        return new double[] {
                from[0] + (to[0] - from[0]) * u,
                from[1] + (to[1] - from[1]) * u,
                from[2] + (to[2] - from[2]) * u
        };
    }
    private static double catmull(double p0, double p1, double p2, double p3, double u, double u2, double u3) {
        return 0.5 * ((2.0 * p1) + (-p0 + p2) * u
                + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * u2
                + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * u3);
    }
    private static double[] evaluate(Key key, double time, ScriptBudget budget) {
        // Molang keys are charged to the shared budget; a constant never touches it.
        return new double[] {key.x().eval(time, budget), key.y().eval(time, budget), key.z().eval(time, budget)};
    }

    private static Interp parseInterp(String mode) {
        return switch (mode.toLowerCase(Locale.ROOT)) {
            case "step" -> Interp.STEP;
            case "catmullrom" -> Interp.CATMULL_ROM;
            default -> Interp.LINEAR;
        };
    }
    private static Loop parseLoop(String mode) {
        return switch (mode.toLowerCase(Locale.ROOT)) {
            case "loop" -> Loop.LOOP;
            case "hold" -> Loop.HOLD;
            default -> Loop.ONCE;
        };
    }
    private static Scalar[] scalars(JsonValue raw, double fallback) {
        if (raw instanceof JsonArray array) {
            var values = array.values();
            return new Scalar[] {
                    scalar(values.size() > 0 ? values.get(0) : null, fallback),
                    scalar(values.size() > 1 ? values.get(1) : null, fallback),
                    scalar(values.size() > 2 ? values.get(2) : null, fallback)
            };
        }
        if (raw == null) {
            Scalar constant = Scalar.constant(fallback);
            return new Scalar[] {constant, constant, constant};
        }
        // A single authored value applies to every axis, which is what a uniform scale or a
        // one-component Molang expression means in the Blockbench editor.
        Scalar uniform = scalar(raw, fallback);
        return new Scalar[] {uniform, uniform, uniform};
    }
    private static Scalar scalar(JsonValue raw, double fallback) {
        if (raw instanceof JsonNumber number) return Scalar.constant(number.value());
        if (raw instanceof JsonString text) {
            String trimmed = text.value().trim();
            if (trimmed.isEmpty()) return Scalar.constant(fallback);
            try { return Scalar.constant(Double.parseDouble(trimmed)); }
            catch (NumberFormatException expression) {
                try { return new Scalar(fallback, MolangProgram.compile(trimmed)); }
                catch (RuntimeException unreadable) { return Scalar.constant(fallback); }
            }
        }
        return Scalar.constant(fallback);
    }
    private static String string(JsonValue raw, String fallback) {
        return raw instanceof JsonString text ? text.value() : fallback;
    }
    private static double number(JsonValue raw, double fallback) {
        if (raw instanceof JsonNumber number) return number.value();
        if (raw instanceof JsonString text) {
            try { return Double.parseDouble(text.value().trim()); }
            catch (NumberFormatException notANumber) { return fallback; }
        }
        return fallback;
    }
    private static double lastTime(List<Key> keys) {
        return keys.isEmpty() ? 0.0 : keys.get(keys.size() - 1).time();
    }
}

