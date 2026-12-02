package dev.spm.core.scene;

import dev.spm.core.api.skeleton.BoneAliasTable;
import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.skeleton.MissingBonePolicy;
import dev.spm.core.api.skeleton.SkeletonBinding;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Pure, immutable clip mirroring and skeleton retargeting operations.
 *
 * <p>YZ-plane mirroring transforms:
 * <ul>
 *   <li>Rotation: {@code (x, y, z) -> (x, -y, -z)}</li>
 *   <li>Position: {@code (x, y, z) -> (-x, y, z)}</li>
 *   <li>Scale: untouched</li>
 * </ul>
 *
 * <p>All operations deep-copy keyframes and never mutate inputs. Non-numeric components
 * (such as Molang expression strings) are never corrupted.</p>
 */
public final class ClipOps {

    private ClipOps() {
    }

    /**
     * Immutable keyframe supporting numeric values and opaque Molang expression strings.
     *
     * @param timeSeconds non-negative finite keyframe time in seconds
     * @param pre         optional pre-keyframe 3-element triplet (may be {@code null})
     * @param post        post-keyframe 3-element triplet (non-null)
     */
    public record Keyframe(double timeSeconds, Object[] pre, Object[] post) {
        public Keyframe {
            if (!Double.isFinite(timeSeconds) || timeSeconds < 0.0) {
                throw new IllegalArgumentException("Keyframe time must be finite and non-negative");
            }
            Objects.requireNonNull(post, "post");
            pre = pre == null ? null : pre.clone();
            post = post.clone();
        }

        /** Convenience constructor for a keyframe without distinct pre-data. */
        public Keyframe(double timeSeconds, Object[] post) {
            this(timeSeconds, null, post);
        }

        @Override
        public Object[] pre() {
            return pre == null ? null : pre.clone();
        }

        @Override
        public Object[] post() {
            return post.clone();
        }
    }

    /**
     * Immutable per-bone TRS tracks for a {@link TrackClip}.
     *
     * @param boneName target bone name
     * @param rotation rotation keyframes (degrees or Molang strings)
     * @param position position keyframes (model units or Molang strings)
     * @param scale    scale keyframes (untouched by mirroring)
     */
    public record BoneTrack(String boneName, List<Keyframe> rotation, List<Keyframe> position, List<Keyframe> scale) {
        public BoneTrack {
            if (Objects.requireNonNull(boneName, "boneName").isBlank()) {
                throw new IllegalArgumentException("Bone name must not be blank");
            }
            rotation = rotation == null ? List.of() : List.copyOf(rotation);
            position = position == null ? List.of() : List.copyOf(position);
            scale = scale == null ? List.of() : List.copyOf(scale);
        }
    }

    /**
     * Immutable structured bone-track clip suitable for mirroring, remapping, and retargeting
     * including Molang expression preservation.
     *
     * @param name            clip name
     * @param durationSeconds finite positive clip duration in seconds
     * @param looping         whether the clip loops
     * @param bones           ordered bone tracks
     */
    public record TrackClip(String name, double durationSeconds, boolean looping, List<BoneTrack> bones) {
        public TrackClip {
            Objects.requireNonNull(name, "name");
            if (!Double.isFinite(durationSeconds) || durationSeconds < 0.0) {
                throw new IllegalArgumentException("Clip duration must be finite and non-negative");
            }
            bones = bones == null ? List.of() : List.copyOf(bones);
        }

        /** Finds the first bone track matching {@code boneName}, or {@code null} if absent. */
        public BoneTrack bone(String boneName) {
            for (BoneTrack track : bones) {
                if (track.boneName().equals(boneName)) {
                    return track;
                }
            }
            return null;
        }
    }

    // ---- Pure value helpers (direct delegation target for host ClipSpec) ----

    /**
     * Mirrors a rotation Euler triplet (degrees) across the YZ plane: {@code (x, y, z) -> (x, -y, -z)}.
     *
     * @param x X angle in degrees
     * @param y Y angle in degrees
     * @param z Z angle in degrees
     * @return fresh 3-element float array {@code [x, -y, -z]}
     */
    public static float[] mirrorRotationDeg(float x, float y, float z) {
        return new float[]{x, negateZeroSafe(y), negateZeroSafe(z)};
    }

    /**
     * Mirrors a rotation Euler triplet across the YZ plane: {@code (x, y, z) -> (x, -y, -z)}.
     *
     * @param x X angle
     * @param y Y angle
     * @param z Z angle
     * @return fresh 3-element double array {@code [x, -y, -z]}
     */
    public static double[] mirrorRotation(double x, double y, double z) {
        return new double[]{x, negateZeroSafe(y), negateZeroSafe(z)};
    }

    /**
     * Mirrors a position vector across the YZ plane: {@code (x, y, z) -> (-x, y, z)}.
     *
     * @param x X position
     * @param y Y position
     * @param z Z position
     * @return fresh 3-element float array {@code [-x, y, z]}
     */
    public static float[] mirrorPosition(float x, float y, float z) {
        return new float[]{negateZeroSafe(x), y, z};
    }

    /**
     * Mirrors a position vector across the YZ plane: {@code (x, y, z) -> (-x, y, z)}.
     *
     * @param x X position
     * @param y Y position
     * @param z Z position
     * @return fresh 3-element double array {@code [-x, y, z]}
     */
    public static double[] mirrorPosition(double x, double y, double z) {
        return new double[]{negateZeroSafe(x), y, z};
    }

    /**
     * Mirrors a 3-element keyframe triplet across the YZ plane, always returning a fresh copy.
     *
     * <p>When {@code isRotation} is {@code true}, transforms {@code (x, y, z) -> (x, -y, -z)}.
     * When {@code isRotation} is {@code false} (position), transforms {@code (x, y, z) -> (-x, y, z)}.
     * If any of the first 3 elements is not a {@link Number} (for example, a Molang expression string),
     * all elements are copied untouched so expressions are never corrupted. Boxed numeric types
     * ({@code Double}, {@code Float}, {@code Integer}, {@code Long}) are preserved.</p>
     *
     * @param values     input triplet (may be {@code null})
     * @param isRotation {@code true} for rotation ({@code flip Y, Z}), {@code false} for position ({@code flip X})
     * @return fresh mirrored copy, or {@code null} if {@code values} is {@code null}
     */
    public static Object[] mirrorTriplet(Object[] values, boolean isRotation) {
        if (values == null) {
            return null;
        }
        Object[] out = values.clone();
        if (out.length < 3) {
            return out;
        }
        if (!(out[0] instanceof Number) || !(out[1] instanceof Number) || !(out[2] instanceof Number)) {
            return out;
        }
        if (isRotation) {
            out[1] = negateNumber((Number) out[1]);
            out[2] = negateNumber((Number) out[2]);
        } else {
            out[0] = negateNumber((Number) out[0]);
        }
        return out;
    }

    // ---- Core AnimationClip operations ----

    /**
     * Returns a deep-copied {@link AnimationClip} with all rotation Y/Z and position X curves
     * mirrored across the YZ plane. Scale curves and non-TRS curves are copied untouched.
     *
     * @param clip source clip
     * @return mirrored clip
     */
    public static AnimationClip mirrorAcrossYZ(AnimationClip clip) {
        return mirrorAcrossYZ(clip, bone -> true);
    }

    /**
     * Returns a deep-copied {@link AnimationClip} mirroring curves for bones matching {@code shouldMirrorBone}.
     *
     * <p>Curves follow the {@code <bone>.<channel>.<axis>} naming convention
     * ({@code rotation}, {@code position}, {@code scale}; axes {@code x}, {@code y}, {@code z}).</p>
     *
     * @param clip             source clip
     * @param shouldMirrorBone predicate receiving the bone name prefix
     * @return transformed clip
     */
    public static AnimationClip mirrorAcrossYZ(AnimationClip clip, Predicate<String> shouldMirrorBone) {
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(shouldMirrorBone, "shouldMirrorBone");
        LinkedHashMap<String, KeyframeCurve> mapped = new LinkedHashMap<>(clip.curves().size() * 2);
        for (Map.Entry<String, KeyframeCurve> entry : clip.curves().entrySet()) {
            String key = entry.getKey();
            KeyframeCurve curve = entry.getValue();
            ParsedChannel parsed = ParsedChannel.parse(key);
            if (parsed != null && shouldMirrorBone.test(parsed.bone) && parsed.negatedOnMirror()) {
                mapped.put(key, negateCurve(curve));
            } else {
                mapped.put(key, copyCurve(curve));
            }
        }
        return new AnimationClip(clip.name(), clip.durationSeconds(), clip.looping(), mapped, clip.cues());
    }

    /**
     * Retargets an {@link AnimationClip} onto a target {@link SkeletonBinding} using {@code policy},
     * renaming bone curves and automatically mirroring when target bone side opposes preset side
     * or when {@link MissingBonePolicy#MIRRORED_COUNTERPART} is applied.
     *
     * <p>Direct semantic bindings take precedence over fallback bindings when two source bones
     * would otherwise map onto the same target bone.</p>
     *
     * @param clip    source clip
     * @param binding target skeleton binding
     * @param policy  missing bone fallback policy
     * @return retargeted clip
     */
    public static AnimationClip retarget(AnimationClip clip, SkeletonBinding binding, MissingBonePolicy policy) {
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(policy, "policy");

        LinkedHashMap<String, KeyframeCurve> directCurves = new LinkedHashMap<>();
        LinkedHashMap<String, KeyframeCurve> fallbackCurves = new LinkedHashMap<>();

        for (Map.Entry<String, KeyframeCurve> entry : clip.curves().entrySet()) {
            String key = entry.getKey();
            KeyframeCurve curve = entry.getValue();
            ParsedChannel parsed = ParsedChannel.parse(key);
            if (parsed == null) {
                directCurves.put(key, copyCurve(curve));
                continue;
            }
            BoneSemantic semantic = BoneAliasTable.semanticOf(parsed.bone);
            if (semantic == null) {
                if (binding.boneNames().contains(parsed.bone)) {
                    directCurves.put(key, copyCurve(curve));
                }
                continue;
            }
            SkeletonBinding.Resolution res = binding.resolveTarget(semantic, policy);
            if (!res.isResolved()) {
                continue;
            }
            boolean mirror = shouldMirrorRetarget(parsed.bone, res, binding);
            String targetKey = res.targetBone() + "." + parsed.channel + "." + parsed.axis;
            KeyframeCurve outCurve = (mirror && parsed.negatedOnMirror()) ? negateCurve(curve) : copyCurve(curve);
            if (res.directMatch()) {
                directCurves.put(targetKey, outCurve);
            } else {
                fallbackCurves.putIfAbsent(targetKey, outCurve);
            }
        }

        LinkedHashMap<String, KeyframeCurve> merged = new LinkedHashMap<>(directCurves);
        for (Map.Entry<String, KeyframeCurve> entry : fallbackCurves.entrySet()) {
            merged.putIfAbsent(entry.getKey(), entry.getValue());
        }
        return new AnimationClip(clip.name(), clip.durationSeconds(), clip.looping(), merged, clip.cues());
    }

    // ---- Structured TrackClip operations (full TRS + Molang preservation) ----

    /**
     * Deep-copies a {@link TrackClip} mirroring every bone across the YZ plane.
     *
     * @param clip source track clip
     * @return mirrored track clip
     */
    public static TrackClip mirrorAcrossYZ(TrackClip clip) {
        Objects.requireNonNull(clip, "clip");
        return remapAndMirror(clip, UnaryOperator.identity(), (preset, target) -> true);
    }

    /**
     * Deep-copies a {@link TrackClip}, remapping bone names with {@code boneMapper} and mirroring
     * rotation/position tracks whenever {@code shouldMirror.test(sourceBone, targetBone)} is {@code true}.
     *
     * <p>Scale tracks and Molang expression components are always preserved untouched. If {@code boneMapper}
     * returns {@code null}, the bone track is omitted.</p>
     *
     * @param clip         source track clip
     * @param boneMapper   maps source bone name to target bone name (or {@code null} to omit)
     * @param shouldMirror predicate {@code (sourceBone, targetBone) -> mirror}
     * @return remapped immutable track clip
     */
    public static TrackClip remapAndMirror(
            TrackClip clip,
            UnaryOperator<String> boneMapper,
            BiPredicate<String, String> shouldMirror) {
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(boneMapper, "boneMapper");
        Objects.requireNonNull(shouldMirror, "shouldMirror");
        List<BoneTrack> outBones = new ArrayList<>(clip.bones().size());
        for (BoneTrack track : clip.bones()) {
            String target = boneMapper.apply(track.boneName());
            if (target == null) {
                continue;
            }
            boolean mirror = shouldMirror.test(track.boneName(), target);
            outBones.add(copyBoneTrack(track, target, mirror));
        }
        return new TrackClip(clip.name(), clip.durationSeconds(), clip.looping(), outBones);
    }

    /**
     * Retargets a {@link TrackClip} onto a target {@link SkeletonBinding} using {@code policy},
     * automatically mirroring opposite-side bones and {@link MissingBonePolicy#MIRRORED_COUNTERPART}
     * fallbacks while leaving Molang expressions and scale tracks untouched.
     *
     * @param clip    source track clip
     * @param binding target skeleton binding
     * @param policy  missing bone fallback policy
     * @return retargeted immutable track clip
     */
    public static TrackClip retarget(TrackClip clip, SkeletonBinding binding, MissingBonePolicy policy) {
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(policy, "policy");

        LinkedHashMap<String, BoneTrack> directTracks = new LinkedHashMap<>();
        LinkedHashMap<String, BoneTrack> fallbackTracks = new LinkedHashMap<>();

        for (BoneTrack track : clip.bones()) {
            String sourceBone = track.boneName();
            BoneSemantic semantic = BoneAliasTable.semanticOf(sourceBone);
            if (semantic == null) {
                if (binding.boneNames().contains(sourceBone)) {
                    directTracks.put(sourceBone, copyBoneTrack(track, sourceBone, false));
                }
                continue;
            }
            SkeletonBinding.Resolution res = binding.resolveTarget(semantic, policy);
            if (!res.isResolved()) {
                continue;
            }
            boolean mirror = shouldMirrorRetarget(sourceBone, res, binding);
            BoneTrack copied = copyBoneTrack(track, res.targetBone(), mirror);
            if (res.directMatch()) {
                directTracks.put(res.targetBone(), copied);
            } else {
                fallbackTracks.putIfAbsent(res.targetBone(), copied);
            }
        }

        LinkedHashMap<String, BoneTrack> merged = new LinkedHashMap<>(directTracks);
        for (Map.Entry<String, BoneTrack> entry : fallbackTracks.entrySet()) {
            merged.putIfAbsent(entry.getKey(), entry.getValue());
        }
        return new TrackClip(clip.name(), clip.durationSeconds(), clip.looping(), new ArrayList<>(merged.values()));
    }

    // ---- Internal helpers ----

    private static boolean shouldMirrorRetarget(
            String sourceBone,
            SkeletonBinding.Resolution res,
            SkeletonBinding binding) {
        float presetSide = BoneAliasTable.presetSideOf(sourceBone);
        float targetSide = binding.sideOf(res.targetBone());
        if (presetSide != 0.0f && targetSide != 0.0f) {
            return presetSide * targetSide < 0.0f;
        }
        return res.mirrored();
    }

    private static BoneTrack copyBoneTrack(BoneTrack src, String targetName, boolean mirror) {
        List<Keyframe> rot = copyKeyframes(src.rotation(), mirror, true);
        List<Keyframe> pos = copyKeyframes(src.position(), mirror, false);
        List<Keyframe> scl = copyKeyframes(src.scale(), false, false);
        return new BoneTrack(targetName, rot, pos, scl);
    }

    private static List<Keyframe> copyKeyframes(List<Keyframe> src, boolean mirror, boolean isRotation) {
        if (src.isEmpty()) {
            return List.of();
        }
        List<Keyframe> out = new ArrayList<>(src.size());
        for (Keyframe frame : src) {
            Object[] pre = mirror ? mirrorTriplet(frame.pre(), isRotation) : frame.pre();
            Object[] post = mirror ? mirrorTriplet(frame.post(), isRotation) : frame.post();
            out.add(new Keyframe(frame.timeSeconds(), pre, post));
        }
        return out;
    }

    private static KeyframeCurve copyCurve(KeyframeCurve curve) {
        List<KeyframeCurve.Key> keys = new ArrayList<>(curve.keys().size());
        for (KeyframeCurve.Key key : curve.keys()) {
            keys.add(new KeyframeCurve.Key(key.timeSeconds(), key.value()));
        }
        return new KeyframeCurve(keys, curve.interpolation());
    }

    private static KeyframeCurve negateCurve(KeyframeCurve curve) {
        List<KeyframeCurve.Key> keys = new ArrayList<>(curve.keys().size());
        for (KeyframeCurve.Key key : curve.keys()) {
            keys.add(new KeyframeCurve.Key(key.timeSeconds(), negateZeroSafe(key.value())));
        }
        return new KeyframeCurve(keys, curve.interpolation());
    }

    private static float negateZeroSafe(float value) {
        return value == 0.0f ? 0.0f : -value;
    }

    private static double negateZeroSafe(double value) {
        return value == 0.0 ? 0.0 : -value;
    }

    private static Number negateNumber(Number value) {
        if (value instanceof Double d) {
            return negateZeroSafe(d.doubleValue());
        }
        if (value instanceof Long l) {
            return -l.longValue();
        }
        if (value instanceof Integer i) {
            return -i.intValue();
        }
        return negateZeroSafe(value.floatValue());
    }

    private record ParsedChannel(String bone, String channel, String axis) {
        static ParsedChannel parse(String curveKey) {
            int lastDot = curveKey.lastIndexOf('.');
            if (lastDot <= 0 || lastDot == curveKey.length() - 1) {
                return null;
            }
            int prevDot = curveKey.lastIndexOf('.', lastDot - 1);
            if (prevDot <= 0) {
                return null;
            }
            String bone = curveKey.substring(0, prevDot);
            String channel = curveKey.substring(prevDot + 1, lastDot).toLowerCase(Locale.ROOT);
            String axis = curveKey.substring(lastDot + 1).toLowerCase(Locale.ROOT);
            boolean validChannel = "rotation".equals(channel) || "position".equals(channel) || "scale".equals(channel);
            boolean validAxis = "x".equals(axis) || "y".equals(axis) || "z".equals(axis);
            if (!validChannel || !validAxis) {
                return null;
            }
            return new ParsedChannel(bone, channel, axis);
        }

        boolean negatedOnMirror() {
            if ("rotation".equals(channel)) {
                return "y".equals(axis) || "z".equals(axis);
            }
            if ("position".equals(channel)) {
                return "x".equals(axis);
            }
            return false;
        }
    }
}
