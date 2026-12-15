package dev.spm.core.format.bbmodel;

import dev.spm.core.api.AnimationCapabilities;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonNumber;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import dev.spm.core.scene.MolangContext;
import dev.spm.core.scene.AnimationSampler;
import dev.spm.core.scene.MolangProgram;
import dev.spm.core.scene.ScriptBudget;
import java.util.ArrayList;
import java.util.Collections;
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
 * <p>Every authored timing field is acted on, not merely stored:
 * <ul>
 *   <li>{@code start_delay} holds the clip at its first key until that many seconds have passed;</li>
 *   <li>{@code blend_weight} scales the clip's contribution; a Molang expression is evaluated per
 *       sample against {@code anim_time}, {@code delta_time} and {@code life_time};</li>
 *   <li>{@code anim_time_update} replaces the {@code anim_time} used by Molang keyframes, with
 *       {@code delta_time} supplied by the caller's overload;</li>
 *   <li>{@code sound_effects}/{@code particle_effects} are released through
 *       {@link #soundCues} and {@link #particleCues}, which report exactly the cues a frame window
 *       crossed (looping windows included).</li>
 * </ul>
 * {@link #capabilities(ModelDocument)} reports which of those this build actually applies, so a Host
 * can tell a measured feature from an archived field.
 */
public final class BbmodelAnimationLibrary {
    /** Loop behaviour as Blockbench names it: {@code once}, {@code loop} or {@code hold}. */
    public enum Loop { ONCE, LOOP, HOLD }
    /**
     * One authored sound or particle cue, in animation-local seconds.
     *
     * <p>{@code locator} and {@code preEffectScript} are the author's own strings, carried verbatim
     * from {@code particle_effects[].locator} and {@code particle_effects[].pre_effect_script}.
     * Either may be {@code null} when the author did not write it: a cue without a locator is not a
     * cue with an empty locator, and the kernel does not invent one. The two-argument constructor is
     * the pre-1.3.6 shape and remains, so an existing caller keeps compiling; the {@code Optional}
     * accessors are for callers that prefer not to test for {@code null}.
     */
    public record Cue(double timeSeconds, String name, String locator, String preEffectScript) {
        public Cue {
            if (!Double.isFinite(timeSeconds) || timeSeconds < 0) throw new IllegalArgumentException("Invalid cue time");
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Blank cue name");
        }
        /** A cue without a locator or pre-effect script, as sound effects and simple particles are written. */
        public Cue(double timeSeconds, String name) {
            this(timeSeconds, name, null, null);
        }
        /** The authored locator name, or empty when the author wrote none. */
        public java.util.Optional<String> locatorName() { return java.util.Optional.ofNullable(locator); }
        /** The authored pre-effect script, or empty when the author wrote none. */
        public java.util.Optional<String> preEffectScriptText() { return java.util.Optional.ofNullable(preEffectScript); }
    }
    /**
     * One compiled clip. {@code lengthSeconds} is the longer of the authored
     * {@code animation_length} and the last authored key, so a clip whose length field is missing
     * still plays all of its keys.
     *
     * <p>{@code timelineEffects} carries authored instruction text verbatim from the animator's
     * {@code timeline} map; this class does not execute those instructions, and
     * {@link BbmodelAnimationLibrary#capabilities(ModelDocument)} continues to report
     * {@code timeline} as ineffective. {@code blendWeightExpression} is the authored Molang text
     * when {@code blend_weight} was an expression rather than a number; {@code blendWeight} remains
     * the numeric fallback used when that expression is unreadable or non-finite.
     */
    public record Clip(String name, double lengthSeconds, Loop loop, boolean override,
                       String animTimeUpdate, double startDelaySeconds, double blendWeight,
                       List<Cue> soundEffects, List<Cue> particleEffects,
                       List<Cue> timelineEffects, String blendWeightExpression) {
        public Clip {
            if (Objects.requireNonNull(name).isBlank()) throw new IllegalArgumentException("Blank clip name");
            if (!Double.isFinite(lengthSeconds) || lengthSeconds < 0) throw new IllegalArgumentException("Invalid clip length");
            if (!Double.isFinite(startDelaySeconds) || startDelaySeconds < 0) throw new IllegalArgumentException("Invalid start delay");
            if (!Double.isFinite(blendWeight) || blendWeight < 0) throw new IllegalArgumentException("Invalid blend weight");
            Objects.requireNonNull(loop);
            soundEffects = List.copyOf(soundEffects);
            particleEffects = List.copyOf(particleEffects);
            timelineEffects = List.copyOf(timelineEffects);
        }
        /** Pre-1.4 shape kept for callers compiled against the original record constructor. */
        public Clip(String name, double lengthSeconds, Loop loop, boolean override,
                    String animTimeUpdate, double startDelaySeconds, double blendWeight,
                    List<Cue> soundEffects, List<Cue> particleEffects) {
            this(name, lengthSeconds, loop, override, animTimeUpdate, startDelaySeconds, blendWeight,
                    soundEffects, particleEffects, List.of(), null);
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
    /** A compiled clip plus the optional Molang programs that scale and re-time it. */
    private record Compiled(Clip clip, List<Track> tracks, MolangProgram blendWeight,
                            MolangProgram animTimeUpdate) {}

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
        return new BbmodelAnimationLibrary(Collections.unmodifiableMap(compiled), budget, names.size());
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

    /**
     * Reports which authored animation features this build applies to {@code document}.
     *
     * <p>Every flag is measured from the archived payload and from what this class and
     * {@link BbmodelControllerLibrary} actually evaluate. {@code timeline} is always {@code false}:
     * Blockbench's instruction timeline is archived but not executed here, so it is declared rather
     * than silently ignored. A document without an {@code animations} array reports
     * {@link AnimationCapabilities#none()}.
     */
    public static AnimationCapabilities capabilities(ModelDocument document) {
        Objects.requireNonNull(document);
        boolean rotation = false, position = false, scale = false, override = false;
        boolean blendWeight = false, startDelay = false, soundCues = false, particleCues = false;
        boolean molangKeyframes = false, animTimeUpdate = false;
        JsonValue raw = document.metadata().get("animations");
        if (raw instanceof JsonArray animations) {
            for (JsonValue element : animations.values()) {
                if (!(element instanceof JsonObject animation)) continue;
                if (animation.values().get("override") instanceof ModelDocument.JsonBoolean flag && flag.value()) override = true;
                blendWeight |= present(animation, "blend_weight");
                startDelay |= present(animation, "start_delay");
                if (animation.values().get("anim_time_update") instanceof JsonString update && compiles(update.value())) {
                    animTimeUpdate = true;
                }
                JsonValue rawAnimators = animation.values().get("animators");
                if (!(rawAnimators instanceof JsonObject animators)) continue;
                for (JsonValue rawAnimator : animators.values().values()) {
                    if (!(rawAnimator instanceof JsonObject animator)) continue;
                    soundCues |= hasEntries(animator.values().get("sound_effects"));
                    particleCues |= hasEntries(animator.values().get("particle_effects"));
                    if (animator.values().get("keyframes") instanceof JsonArray baked) {
                        for (JsonValue recipe : baked.values()) {
                            if (!(recipe instanceof JsonObject keyframe)) continue;
                            switch (string(keyframe.values().get("channel"), "")) {
                                case "rotation" -> rotation = true;
                                case "position" -> position = true;
                                case "scale" -> scale = true;
                                default -> { }
                            }
                            molangKeyframes |= molangPoints(keyframe.values().get("data_points"));
                        }
                    } else {
                        rotation |= channel(animator, "rotation", 0.0);
                        position |= channel(animator, "position", 0.0);
                        scale |= channel(animator, "scale", 1.0);
                        molangKeyframes |= molangChannel(animator.values().get("rotation"))
                                || molangChannel(animator.values().get("position"))
                                || molangChannel(animator.values().get("scale"));
                    }
                }
            }
        }
        boolean controllers = BbmodelControllerLibrary.compile(document).controllerCount() > 0;
        return new AnimationCapabilities(AnimationCapabilities.Coverage.MEASURED, rotation, position, scale,
                override, blendWeight, startDelay, false, soundCues, particleCues, controllers,
                molangKeyframes, animTimeUpdate);
    }
    private static boolean present(JsonObject object, String field) {
        JsonValue value = object.values().get(field);
        return value != null && value != ModelDocument.JsonNull.INSTANCE;
    }
    private static boolean hasEntries(JsonValue value) {
        return value instanceof JsonObject object && object.size() > 0;
    }
    private static boolean channel(JsonObject animator, String name, double fallback) {
        JsonValue value = animator.values().get(name);
        return value instanceof JsonObject channel && channel.size() > 0;
    }
    private static boolean molangChannel(JsonValue raw) {
        if (!(raw instanceof JsonObject channel)) return false;
        for (int index = 0; index < channel.size(); index++) {
            JsonValue entry = channel.value(index);
            JsonValue vector = entry;
            if (entry instanceof JsonObject keyframe) {
                vector = keyframe.values().get("post");
                if (vector == null) vector = keyframe.values().get("pre");
                if (vector == null) vector = keyframe.values().get("vector");
            }
            if (vector instanceof JsonArray array) {
                for (JsonValue component : array.values()) if (isExpression(component)) return true;
            } else if (isExpression(vector)) {
                return true;
            }
        }
        return false;
    }
    private static boolean molangPoints(JsonValue raw) {
        if (!(raw instanceof JsonArray points) || points.values().isEmpty()
                || !(points.values().get(0) instanceof JsonObject point)) return false;
        return isExpression(point.values().get("x")) || isExpression(point.values().get("y"))
                || isExpression(point.values().get("z"));
    }
    private static boolean isExpression(JsonValue value) {
        return value instanceof JsonString text && !text.value().isBlank() && !numeric(text.value());
    }
    private static boolean compiles(String expression) {
        try { MolangProgram.compile(expression); return true; } catch (RuntimeException unreadable) { return false; }
    }
    private static boolean numeric(String text) {
        try { Double.parseDouble(text.trim()); return true; } catch (NumberFormatException notANumber) { return false; }
    }

    /** Animation names in authored order. */
    public List<String> names() {
        return clips.keySet().stream().toList();
    }
    /**
     * Authored animation names of {@code document}, verbatim.
     *
     * <p>Read from the archive only: no clip is compiled and no name is translated. A Host that shows
     * a slot list needs exactly this, and the kernel must not invent vocabulary for it.
     */
    public static java.util.Set<String> authorSlots(ModelDocument document) {
        Objects.requireNonNull(document);
        var slots = new java.util.LinkedHashSet<String>();
        JsonValue raw = document.metadata().get("animations");
        if (raw instanceof JsonArray animations) {
            for (JsonValue element : animations.values()) {
                if (!(element instanceof JsonObject animation)) continue;
                if (animation.values().get("name") instanceof JsonString name && !name.value().isBlank()) {
                    slots.add(name.value());
                }
            }
        }
        return slots;
    }
    public int clipCount() { return clips.size(); }
    /** Number of skeleton bones the compiled tracks address. */
    public int boneCount() { return boneCount; }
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
     * <p>{@code seconds} is clip-local time; {@code start_delay} is applied first, then the clip's
     * loop mode is applied so a Host that only advances a playhead does not have to reimplement it:
     * {@code LOOP} wraps into {@code [0, length]}, {@code ONCE} and {@code HOLD} clamp. Within the
     * authored range the result is exactly the additive-blend result of the earlier Figura runtime.
     *
     * <p>The arrays are {@code boneCount * 3} entries in array order. Rotations receive radians,
     * translations receive Blockbench pixels divided by 16, and scales multiply the values already
     * present (they start at 1 for a bind pose). Arrays are modified in place and never reallocated.
     *
     * @throws IllegalArgumentException when the clip is unknown or an array has the wrong length
     */
    public void sample(String name, double seconds, float[] rotations, float[] translations, float[] scales) {
        sample(name, seconds, 0.0, 1.0, rotations, translations, scales);
    }
    /**
     * Applies one clip with an explicit frame delta.
     *
     * <p>{@code deltaSeconds} is only consumed by {@code anim_time_update} as {@code query.delta_time};
     * everything else uses {@code seconds}. A stateless Host passes 0 and still gets a deterministic
     * result, which is why the field is reported as effective rather than merely archived.
     */
    public void sample(String name, double seconds, double deltaSeconds, float[] rotations,
                       float[] translations, float[] scales) {
        sample(name, seconds, deltaSeconds, 1.0, rotations, translations, scales);
    }
    /**
     * Applies one clip with an explicit frame delta and an extra non-negative contribution weight.
     *
     * <p>The multiplier is the runtime selection weight a Host applies on top of the clip's authored
     * {@code blend_weight} (for example a controller binding weight or a transition fade). It scales
     * rotation, translation and scale deltas relative to the base pose; {@code override} clips still
     * replace only the channels they author. Passing {@code 1.0} is identical to the six-argument
     * {@link #sample(String, double, double, float[], float[], float[])}.
     */
    public void sample(String name, double seconds, double deltaSeconds, double contributionWeight,
                       float[] rotations, float[] translations, float[] scales) {
        Objects.requireNonNull(rotations);
        Objects.requireNonNull(translations);
        Objects.requireNonNull(scales);
        int components = Math.multiplyExact(boneCount, 3);
        if (rotations.length != components || translations.length != components || scales.length != components) {
            throw new IllegalArgumentException("Pose arrays must hold " + components + " components");
        }
        if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Non-finite animation time");
        if (!Double.isFinite(deltaSeconds)) throw new IllegalArgumentException("Non-finite frame delta");
        if (!Double.isFinite(contributionWeight) || contributionWeight < 0.0) {
            throw new IllegalArgumentException("Contribution weight must be finite and non-negative");
        }
        var compiled = compiled(name);
        var clip = compiled.clip();
        double authored = Math.max(0.0, seconds - clip.startDelaySeconds());
        double animTime = animTime(compiled, authored, seconds, deltaSeconds);
        double weight = weight(compiled, animTime) * contributionWeight;
        double time = localTime(clip, authored);
        for (Track track : compiled.tracks()) {
            budget.step();
            int base = track.boneIndex() * 3;
            if (!track.rotation().isEmpty()) {
                double[] degrees = sampleTrack(track.rotation(), time, animTime, 0.0, budget);
                for (int axis = 0; axis < 3; axis++) {
                    float delta = (float) (Math.toRadians(degrees[axis]) * weight);
                    rotations[base + axis] = clip.override() ? delta : rotations[base + axis] + delta;
                }
            }
            if (!track.position().isEmpty()) {
                double[] pixels = sampleTrack(track.position(), time, animTime, 0.0, budget);
                for (int axis = 0; axis < 3; axis++) {
                    float delta = (float) (pixels[axis] / 16.0 * weight);
                    translations[base + axis] = clip.override() ? delta : translations[base + axis] + delta;
                }
            }
            if (!track.scale().isEmpty()) {
                double[] factors = sampleTrack(track.scale(), time, animTime, 1.0, budget);
                for (int axis = 0; axis < 3; axis++) {
                    double blended = 1.0 + (factors[axis] - 1.0) * weight;
                    scales[base + axis] = clip.override() ? (float) blended : (float) (scales[base + axis] * blended);
                }
            }
        }
    }

    /**
     * Sound cues a playback window crossed, in authored time.
     *
     * <p>A window {@code (from, to]} is expressed in the same time base the caller passes to
     * {@link #sample}: clip-local seconds after {@code start_delay} was removed. A looping clip wraps,
     * so a window longer than the clip reports each pass at most 64 times, which bounds the work a
     * hostile length cannot inflate.
     */
    public List<Cue> soundCues(String name, double fromSeconds, double toSeconds) {
        return cues(compiled(name).clip(), compiled(name).clip().soundEffects(), fromSeconds, toSeconds);
    }
    /** Particle cues a playback window crossed; identical window rules to {@link #soundCues}. */
    public List<Cue> particleCues(String name, double fromSeconds, double toSeconds) {
        return cues(compiled(name).clip(), compiled(name).clip().particleEffects(), fromSeconds, toSeconds);
    }
    /**
     * Authored timeline instruction cues a playback window crossed. Identical window rules to
     * {@link #soundCues}: a cue on a later loop pass keeps its authored text and carries the
     * occurrence time in {@link Cue#timeSeconds()}. The instructions are data here and are not run.
     */
    public List<Cue> timelineCues(String name, double fromSeconds, double toSeconds) {
        return cues(compiled(name).clip(), compiled(name).clip().timelineEffects(), fromSeconds, toSeconds);
    }
    private static List<Cue> cues(Clip clip, List<Cue> authored, double from, double to) {
        if (!Double.isFinite(from) || !Double.isFinite(to) || to <= from || authored.isEmpty()) return List.of();
        double length = clip.lengthSeconds();
        var fired = new ArrayList<Cue>();
        for (Cue cue : authored) {
            if (clip.loop() != Loop.LOOP || !(length > 0.0)) {
                if (cue.timeSeconds() > from && cue.timeSeconds() <= to) fired.add(cue);
                continue;
            }
            for (int pass = 0; pass < 64; pass++) {
                double at = cue.timeSeconds() + pass * length;
                if (at > to) break;
                // The pass moves the time, never the author's payload: a cue on its second pass must
                // still name its locator and its pre-effect script.
                if (at > from) fired.add(new Cue(at, cue.name(), cue.locator(), cue.preEffectScript()));
            }
        }
        fired.sort(Comparator.comparingDouble(Cue::timeSeconds));
        return List.copyOf(fired);
    }

    /** The time Molang keys are evaluated against, after the compiled {@code anim_time_update}. */
    private double animTime(Compiled compiled, double authored, double seconds, double deltaSeconds) {
        MolangProgram update = compiled.animTimeUpdate();
        if (update == null) return authored;
        try {
            var context = new MolangContext(Map.of("anim_time", authored, "delta_time", deltaSeconds,
                    "life_time", seconds), Map.of(), Map.of(), budget);
            double value = update.evaluate(context);
            // Match the coded sampler: a negative or non-finite rewrite falls back to the authored
            // time instead of evaluating Molang keys at an unrepresentable playhead.
            return Double.isFinite(value) && value >= 0.0 ? value : authored;
        } catch (RuntimeException unreadable) {
            return authored;
        }
    }
    /** The clip's contribution weight; a Molang {@code blend_weight} is evaluated per sample. */
    private double weight(Compiled compiled, double animTime) {
        var clip = compiled.clip();
        if (compiled.blendWeight() == null) return clip.blendWeight();
        try {
            var context = new MolangContext(Map.of("anim_time", animTime), Map.of(), Map.of(), budget);
            double value = compiled.blendWeight().evaluate(context);
            return Double.isFinite(value) ? Math.max(0.0, value) : clip.blendWeight();
        } catch (RuntimeException unreadable) {
            return clip.blendWeight();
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
        String animTimeUpdate = null;
        MolangProgram animTimeUpdateProgram = null;
        if (animation.values().get("anim_time_update") instanceof JsonString text) {
            try {
                animTimeUpdateProgram = MolangProgram.compile(text.value());
                animTimeUpdate = text.value();
            } catch (RuntimeException unreadable) {
                animTimeUpdateProgram = null;
            }
        }
        double startDelay = Math.max(0.0, number(animation.values().get("start_delay"), 0.0));
        double blendWeight = Math.max(0.0, number(animation.values().get("blend_weight"), 1.0));
        var tracks = new ArrayList<Track>();
        var sounds = new ArrayList<Cue>();
        var particles = new ArrayList<Cue>();
        var timelines = new ArrayList<Cue>();
        JsonValue rawAnimators = animation.values().get("animators");
        if (rawAnimators instanceof JsonObject animators) {
            for (JsonValue raw : animators.values().values()) {
                if (!(raw instanceof JsonObject animator)) continue;
                collectCues(animator, "sound_effects", sounds);
                collectCues(animator, "particle_effects", particles);
                collectCues(animator, "timeline", timelines);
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
        timelines.sort(Comparator.comparingDouble(Cue::timeSeconds));
        MolangProgram weightProgram = null;
        JsonValue rawWeight = animation.values().get("blend_weight");
        String blendWeightExpression = null;
        if (rawWeight instanceof JsonString text && !text.value().isBlank() && !numeric(text.value())) {
            blendWeightExpression = text.value();
            try { weightProgram = MolangProgram.compile(text.value().trim()); }
            catch (RuntimeException unreadable) { weightProgram = null; }
        }
        return new Compiled(new Clip(name, length, loop, override, animTimeUpdate, startDelay, blendWeight,
                List.copyOf(sounds), List.copyOf(particles), List.copyOf(timelines), blendWeightExpression),
                List.copyOf(tracks), weightProgram, animTimeUpdateProgram);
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
            collectCueValues(time, cues.value(index), into);
        }
    }
    /** Reads one authored cue value; an array is the authored multi-cue shorthand for one time. */
    private static void collectCueValues(double time, JsonValue entry, List<Cue> into) {
        if (entry instanceof JsonArray array) {
            for (JsonValue element : array.values()) collectCueValues(time, element, into);
            return;
        }
        String effect;
        String locator = null;
        String preEffectScript = null;
        if (entry instanceof JsonString text) {
            effect = text.value();
        } else if (entry instanceof JsonObject object) {
            JsonValue rawEffect = object.values().get("effect");
            if (rawEffect == null) rawEffect = object.values().get("script");
            if (rawEffect == null) rawEffect = object.values().get("command");
            effect = string(rawEffect, "");
            locator = optionalText(object, "locator");
            preEffectScript = optionalText(object, "pre_effect_script");
        } else {
            effect = "";
        }
        if (!effect.isBlank()) into.add(new Cue(time, effect, locator, preEffectScript));
    }
    /** A string field, or {@code null} when the author wrote nothing usable there. */
    private static String optionalText(JsonObject object, String field) {
        JsonValue value = object.values().get(field);
        if (!(value instanceof JsonString text) || text.value().isBlank()) return null;
        return text.value();
    }

    private static double[] sampleTrack(List<Key> keys, double time, double animTime, double empty, ScriptBudget budget) {
        if (keys.isEmpty()) return new double[] {empty, empty, empty};
        Key first = keys.get(0);
        if (time <= first.time() || keys.size() == 1) return evaluate(first, animTime, budget);
        Key last = keys.get(keys.size() - 1);
        if (time >= last.time()) return evaluate(last, animTime, budget);
        int left = 0;
        for (int index = 0; index < keys.size() - 1; index++) {
            if (keys.get(index + 1).time() >= time) { left = index; break; }
        }
        Key start = keys.get(left), end = keys.get(left + 1);
        double[] from = evaluate(start, animTime, budget);
        if (start.interp() == Interp.STEP || end.time() == start.time()) return from;
        double[] to = evaluate(end, animTime, budget);
        double u = (time - start.time()) / (end.time() - start.time());
        boolean catmull = start.interp() == Interp.CATMULL_ROM || end.interp() == Interp.CATMULL_ROM;
        double[] before = from, after = to;
        if (catmull) {
            before = left > 0 ? evaluate(keys.get(left - 1), animTime, budget) : from;
            after = left + 2 < keys.size() ? evaluate(keys.get(left + 2), animTime, budget) : to;
        }
        double[] out = new double[3];
        // Shared curve: the Blockbench authored profile is the uniform cardinal spline.
        AnimationSampler.interpolate(catmull ? AnimationSampler.Interpolation.CATMULL_ROM
                        : AnimationSampler.Interpolation.LINEAR,
                AnimationSampler.SamplingProfile.CARDINAL, u, time,
                start.time(), start.time(), end.time(), end.time(), before, from, to, after, out);
        return out;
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
