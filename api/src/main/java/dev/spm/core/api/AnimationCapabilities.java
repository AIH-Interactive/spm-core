package dev.spm.core.api;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which authored animation features this document actually evaluates.
 *
 * <p>The distinction matters because "the file contains the field" and "this runtime acts on the
 * field" are different facts, and a Host that reads a value nothing applies ends up with a model
 * whose animation is silently wrong. Every entry here is measured by the importer that produced the
 * document: a flag is {@code true} only when the sampling or cue API in this build consumes that
 * field. {@link Coverage#MEASURED} says the importer inspected the animation payload;
 * {@link Coverage#NOT_PROBED} means the format path in this build does not report capability, and
 * the booleans must then be read as "not asserted" rather than "absent".
 *
 * <p>The list is intentionally flat and boolean: it is a capability record a Host can branch on, not
 * a vocabulary. Names of authored states and slots travel separately, verbatim, in
 * {@link ModelSummary#authorSlots()}; the kernel never invents animation vocabulary.
 */
public record AnimationCapabilities(Coverage coverage, boolean rotation, boolean position, boolean scale,
                                    boolean override, boolean blendWeight, boolean startDelay,
                                    boolean timeline, boolean soundCues, boolean particleCues,
                                    boolean controllers, boolean molangKeyframes, boolean animTimeUpdate) {
    /** Whether the flags describe a measurement or are simply not reported for this format. */
    public enum Coverage { MEASURED, NOT_PROBED }

    public AnimationCapabilities {
        if (coverage == null) throw new IllegalArgumentException("Missing capability coverage");
        if (coverage == Coverage.NOT_PROBED
                && (rotation || position || scale || override || blendWeight || startDelay || timeline
                    || soundCues || particleCues || controllers || molangKeyframes || animTimeUpdate)) {
            throw new IllegalArgumentException("An unprobed capability record cannot assert a feature");
        }
    }
    /** No animation payload is evaluated here, and this build does not measure the format. */
    public static AnimationCapabilities unprobed() {
        return new AnimationCapabilities(Coverage.NOT_PROBED, false, false, false, false, false, false,
                false, false, false, false, false, false);
    }
    /**
     * Union of two measurements, used when an import produces several documents.
     *
     * <p>The result is {@link Coverage#MEASURED} as soon as either side was measured: a container
     * holding one measured document and one unprobed one still reports what the measured one proves.
     */
    public static AnimationCapabilities merge(AnimationCapabilities left, AnimationCapabilities right) {
        if (left == null) return right;
        if (right == null) return left;
        if (left.coverage == Coverage.NOT_PROBED) return right;
        if (right.coverage == Coverage.NOT_PROBED) return left;
        return new AnimationCapabilities(Coverage.MEASURED,
                left.rotation || right.rotation, left.position || right.position, left.scale || right.scale,
                left.override || right.override, left.blendWeight || right.blendWeight,
                left.startDelay || right.startDelay, left.timeline || right.timeline,
                left.soundCues || right.soundCues, left.particleCues || right.particleCues,
                left.controllers || right.controllers, left.molangKeyframes || right.molangKeyframes,
                left.animTimeUpdate || right.animTimeUpdate);
    }
    /** A measured document without animation data. */
    public static AnimationCapabilities none() {
        return new AnimationCapabilities(Coverage.MEASURED, false, false, false, false, false, false,
                false, false, false, false, false, false);
    }
    /** True when at least one channel is sampled or one cue family is released. */
    public boolean any() {
        return rotation || position || scale || override || blendWeight || startDelay || timeline
                || soundCues || particleCues || controllers || molangKeyframes || animTimeUpdate;
    }
    /** Stable names of the effective entries, in declaration order; empty when nothing is measured. */
    public Set<String> effective() {
        var names = new LinkedHashSet<String>();
        if (rotation) names.add("rotation");
        if (position) names.add("position");
        if (scale) names.add("scale");
        if (override) names.add("override");
        if (blendWeight) names.add("blendWeight");
        if (startDelay) names.add("startDelay");
        if (timeline) names.add("timeline");
        if (soundCues) names.add("soundCues");
        if (particleCues) names.add("particleCues");
        if (controllers) names.add("controllers");
        if (molangKeyframes) names.add("molangKeyframes");
        if (animTimeUpdate) names.add("animTimeUpdate");
        return Set.copyOf(names);
    }
    /** Stable names of the entries this record declares as not effective. */
    public Set<String> ineffective() {
        List<String> all = List.of("rotation", "position", "scale", "override", "blendWeight",
                "startDelay", "timeline", "soundCues", "particleCues", "controllers",
                "molangKeyframes", "animTimeUpdate");
        var effective = effective();
        var missing = new LinkedHashSet<String>();
        for (String name : all) if (!effective.contains(name)) missing.add(name);
        return Set.copyOf(missing);
    }
    /** Same coverage with one entry replaced; used by importers that measure fields one at a time. */
    public AnimationCapabilities with(String name, boolean value) {
        return new AnimationCapabilities(Coverage.MEASURED, "rotation".equals(name) ? value : rotation,
                "position".equals(name) ? value : position, "scale".equals(name) ? value : scale,
                "override".equals(name) ? value : override, "blendWeight".equals(name) ? value : blendWeight,
                "startDelay".equals(name) ? value : startDelay, "timeline".equals(name) ? value : timeline,
                "soundCues".equals(name) ? value : soundCues, "particleCues".equals(name) ? value : particleCues,
                "controllers".equals(name) ? value : controllers, "molangKeyframes".equals(name) ? value : molangKeyframes,
                "animTimeUpdate".equals(name) ? value : animTimeUpdate);
    }
}
