package dev.spm.core.format.bbmodel;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.ModelDocument;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable runtime animation source over a compiled {@link BbmodelAnimationLibrary}.
 *
 * <p>This is the Core-owned hand-off a Host renders from: the catalog describes every authored clip,
 * {@link #sample} evaluates that clip at a time into a final local {@link BonePose}, and the cue
 * queries report the authored sound, particle and timeline events a playback window crossed. Core
 * units are already the output units: rotations are radians, translations are blocks and scales are
 * multipliers. No author-unit inverse conversion, keyframe resampling or write-back into a Host
 * {@code RawYsmModel} happens here.
 *
 * <p>{@link #sample} delegates directly to {@link BbmodelAnimationLibrary#sample} exactly once per
 * call, so the expressions (including {@code anim_time_update} and Molang {@code blend_weight}) are
 * evaluated by the same Core sampler the library already owns. The returned pose uses {@code basePose}
 * for the additive base and for visibility/glow channels; {@code override} clips replace only the
 * channels they author, as in the library.
 *
 * <p>Cues are structured data, not lowered script text. A timeline cue's {@link EventCue#name()} is
 * the author's instruction text verbatim; this source carries it and does not execute it. Loop passes
 * retain the author's field values (locator, pre-effect script) and report the occurrence time.
 */
public final class BbmodelAnimationSource {
    /** Which authored animation event family a cue came from. */
    public enum CueKind { SOUND, PARTICLE, TIMELINE }

    /**
     * One authored sound, particle or timeline cue at its occurrence time in clip-local seconds.
     *
     * <p>{@code name} is the sound selector, particle effect selector or timeline instruction text.
     * {@code locator} and {@code preEffectScript} are the author's own strings when written and
     * {@code null} otherwise; a missing locator is not turned into an empty locator.
     */
    public record EventCue(CueKind kind, double timeSeconds, String name, String locator, String preEffectScript) {
        public EventCue {
            Objects.requireNonNull(kind, "kind");
            if (!Double.isFinite(timeSeconds) || timeSeconds < 0.0) {
                throw new IllegalArgumentException("Invalid cue time");
            }
            if (Objects.requireNonNull(name, "name").isBlank()) throw new IllegalArgumentException("Blank cue name");
        }

        /** The authored locator name, or empty when the author wrote none. */
        public java.util.Optional<String> locatorName() {
            return java.util.Optional.ofNullable(locator);
        }

        /** The authored pre-effect script, or empty when the author wrote none. */
        public java.util.Optional<String> preEffectScriptText() {
            return java.util.Optional.ofNullable(preEffectScript);
        }
    }

    /**
     * Runtime-facing metadata for one clip.
     *
     * <p>{@code blendWeight} is the numeric authored weight, or the numeric fallback used when
     * {@code blend_weight} is an expression. {@code blendWeightExpression} is the authored Molang
     * expression verbatim (or {@code null} when the weight is numeric); it is evaluated for each
     * sample and is not baked into this catalog. {@code animTimeUpdate} is the effective authored
     * expression verbatim, or {@code null} when absent/unusable.
     */
    public record ClipInfo(String name, double lengthSeconds, BbmodelAnimationLibrary.Loop loop,
                           double blendWeight, String blendWeightExpression, String animTimeUpdate,
                           double startDelaySeconds, boolean override) {
        public ClipInfo {
            if (Objects.requireNonNull(name, "name").isBlank()) throw new IllegalArgumentException("Blank clip name");
            if (!Double.isFinite(lengthSeconds) || lengthSeconds < 0.0) {
                throw new IllegalArgumentException("Invalid clip length");
            }
            Objects.requireNonNull(loop, "loop");
            if (!Double.isFinite(blendWeight) || blendWeight < 0.0) {
                throw new IllegalArgumentException("Invalid blend weight");
            }
            if (!Double.isFinite(startDelaySeconds) || startDelaySeconds < 0.0) {
                throw new IllegalArgumentException("Invalid start delay");
            }
        }
    }

    private final BbmodelAnimationLibrary library;
    private final BonePose basePose;
    private final Map<String, ClipInfo> catalog;
    private final List<String> names;

    private BbmodelAnimationSource(BbmodelAnimationLibrary library, BonePose basePose) {
        this.library = library;
        this.basePose = basePose;
        var infos = new LinkedHashMap<String, ClipInfo>();
        for (String name : library.names()) {
            BbmodelAnimationLibrary.Clip clip = library.clip(name);
            infos.put(name, new ClipInfo(clip.name(), clip.lengthSeconds(), clip.loop(), clip.blendWeight(),
                    clip.blendWeightExpression(), clip.animTimeUpdate(), clip.startDelaySeconds(), clip.override()));
        }
        this.catalog = Collections.unmodifiableMap(infos);
        this.names = List.copyOf(infos.keySet());
    }

    /** Compiles the document's animation archive and binds its own bind pose as the default base. */
    public static BbmodelAnimationSource compile(ModelDocument document) {
        Objects.requireNonNull(document, "document");
        return compile(document, BbmodelAnimationLibrary.compile(document));
    }

    /**
     * Wraps an already compiled library for {@code document}; the document's bind pose is the default.
     *
     * @throws IllegalArgumentException when the library was compiled for another skeleton size
     */
    public static BbmodelAnimationSource compile(ModelDocument document, BbmodelAnimationLibrary library) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(library, "library");
        if (library.boneCount() != document.skeleton().boneCount()) {
            throw new IllegalArgumentException("Animation library and document skeletons disagree");
        }
        return new BbmodelAnimationSource(library, document.bindPose());
    }

    /**
     * Wraps an already compiled library with an explicit base pose (for example a Host's final bind pose).
     *
     * @throws IllegalArgumentException when the pose and library bone counts disagree
     */
    public static BbmodelAnimationSource of(BbmodelAnimationLibrary library, BonePose basePose) {
        Objects.requireNonNull(library, "library");
        Objects.requireNonNull(basePose, "basePose");
        if (library.boneCount() != basePose.boneCount()) {
            throw new IllegalArgumentException("Animation library and base pose skeletons disagree");
        }
        return new BbmodelAnimationSource(library, basePose);
    }

    /** The compiled sampling library this source delegates to. */
    public BbmodelAnimationLibrary library() { return library; }
    /** Default base pose used by the overloads that do not take one explicitly. */
    public BonePose basePose() { return basePose; }
    public int boneCount() { return library.boneCount(); }
    public int clipCount() { return catalog.size(); }
    /** Animation names in authored order. */
    public List<String> names() { return names; }
    public boolean contains(String name) { return catalog.containsKey(Objects.requireNonNull(name, "name")); }
    /** Catalog entries in authored order. */
    public List<ClipInfo> clips() { return List.copyOf(catalog.values()); }
    /**
     * Metadata of one clip.
     *
     * @throws IllegalArgumentException when no clip has that name
     */
    public ClipInfo clip(String name) {
        ClipInfo info = catalog.get(Objects.requireNonNull(name, "name"));
        if (info == null) throw new IllegalArgumentException("Unknown animation clip: " + name);
        return info;
    }

    /** Samples a clip with {@code deltaSeconds = 0} and the default base pose. */
    public BonePose sample(String name, double seconds) {
        return sample(name, seconds, 0.0, basePose, 1.0);
    }

    /** Samples a clip at {@code seconds} with an explicit frame delta and the default base pose. */
    public BonePose sample(String name, double seconds, double deltaSeconds) {
        return sample(name, seconds, deltaSeconds, basePose, 1.0);
    }

    /** Samples a clip at {@code seconds} against an explicit additive base pose. */
    public BonePose sample(String name, double seconds, double deltaSeconds, BonePose basePose) {
        return sample(name, seconds, deltaSeconds, basePose, 1.0);
    }

    /**
     * Samples a clip with an extra selection/transition weight on top of its authored weight.
     *
     * @param contributionWeight finite, non-negative multiplier for controller bindings or fades
     */
    public BonePose sampleWeighted(String name, double seconds, double deltaSeconds, BonePose basePose,
                                   double contributionWeight) {
        return sample(name, seconds, deltaSeconds, basePose, contributionWeight);
    }

    private BonePose sample(String name, double seconds, double deltaSeconds, BonePose basePose,
                            double contributionWeight) {
        Objects.requireNonNull(basePose, "basePose");
        if (basePose.boneCount() != boneCount()) {
            throw new IllegalArgumentException("Base pose must hold " + boneCount() + " bones");
        }
        float[] rotations = basePose.rotations();
        float[] translations = basePose.translations();
        float[] scales = basePose.scales();
        library.sample(name, seconds, deltaSeconds, contributionWeight, rotations, translations, scales);
        return new BonePose(rotations, translations, scales, basePose.ownHidden(), basePose.childrenHidden(),
                basePose.glow(), basePose.colorsRgba());
    }

    /** Sound cues a playback window crossed, with occurrence times in clip-local seconds. */
    public List<EventCue> soundCues(String name, double fromSeconds, double toSeconds) {
        return mapCues(library.soundCues(name, fromSeconds, toSeconds), CueKind.SOUND);
    }

    /** Particle cues a playback window crossed, with occurrence times in clip-local seconds. */
    public List<EventCue> particleCues(String name, double fromSeconds, double toSeconds) {
        return mapCues(library.particleCues(name, fromSeconds, toSeconds), CueKind.PARTICLE);
    }

    /** Timeline instruction cues a playback window crossed, with the authored text kept verbatim. */
    public List<EventCue> timelineCues(String name, double fromSeconds, double toSeconds) {
        return mapCues(library.timelineCues(name, fromSeconds, toSeconds), CueKind.TIMELINE);
    }

    /**
     * Every authored cue of one clip in its authored time order, without applying a playback window.
     *
     * <p>This is a lossless ordered event list: a value array at one timestamp keeps its order and
     * duplicate entries, and equal-time cues are ordered stably by family (sound, particle, timeline)
     * while preserving authored order inside each family. Loop passes are not expanded here; use
     * {@link #cues(String, double, double)} for occurrence-time dispatch.
     */
    public List<EventCue> authoredCues(String name) {
        BbmodelAnimationLibrary.Clip clip = library.clip(name);
        var all = new ArrayList<EventCue>();
        all.addAll(mapCues(clip.soundEffects(), CueKind.SOUND));
        all.addAll(mapCues(clip.particleEffects(), CueKind.PARTICLE));
        all.addAll(mapCues(clip.timelineEffects(), CueKind.TIMELINE));
        all.sort(Comparator.comparingDouble(EventCue::timeSeconds)
                .thenComparingInt((EventCue cue) -> cue.kind().ordinal()));
        return List.copyOf(all);
    }

    /**
     * All cue families in one playback window, sorted by occurrence time and then by
     * {@link CueKind} declaration order (sound, particle, timeline) for ties.
     *
     * <p>Window semantics match {@link BbmodelAnimationLibrary#soundCues}: the window is
     * {@code (fromSeconds, toSeconds]} in the same clip-local time base after {@code start_delay}
     * was removed, and a looping window longer than the clip reports each pass up to the library's
     * bounded 64-pass limit.
     */
    public List<EventCue> cues(String name, double fromSeconds, double toSeconds) {
        var all = new ArrayList<EventCue>();
        all.addAll(soundCues(name, fromSeconds, toSeconds));
        all.addAll(particleCues(name, fromSeconds, toSeconds));
        all.addAll(timelineCues(name, fromSeconds, toSeconds));
        all.sort(Comparator.comparingDouble(EventCue::timeSeconds)
                .thenComparingInt((EventCue cue) -> cue.kind().ordinal()));
        return List.copyOf(all);
    }

    private static List<EventCue> mapCues(List<BbmodelAnimationLibrary.Cue> cues, CueKind kind) {
        if (cues.isEmpty()) return List.of();
        var mapped = new ArrayList<EventCue>(cues.size());
        for (BbmodelAnimationLibrary.Cue cue : cues) {
            mapped.add(new EventCue(kind, cue.timeSeconds(), cue.name(), cue.locator(), cue.preEffectScript()));
        }
        return List.copyOf(mapped);
    }
}
