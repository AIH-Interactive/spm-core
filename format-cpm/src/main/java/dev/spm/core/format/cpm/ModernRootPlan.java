package dev.spm.core.format.cpm;

import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.api.Skeleton;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable, host-neutral plan derived from Modern CPM {@code ROOT_INFO} declarations retained in
 * {@code ModelDocument.metadata().rootInfo}. It carries metadata only: no Minecraft model part,
 * vanilla default geometry, renderer, or live {@code ModelDefinition} is referenced or mutated.
 *
 * <p>The JSON schema is the one emitted by {@code ModernRootInfoCodec}: each entry declares
 * {@code root}, {@code rootClass}, {@code hidden}, {@code disableVanilla}, {@code pos},
 * {@code rotation}, and optionally {@code createFrom}. Values stay in decoder units:
 * {@code pos} is in Modern pixels (1/682-normalised varVec3 as emitted by the codec) and
 * {@code rotation} is in radians (the codec's angle conversion). No unit or axis conversion is
 * performed here.
 *
 * <p>Two kinds of bindings are represented:
 * <ul>
 *   <li>An ordinary binding ({@code createFrom == 0}, including an omitted field) targets an
 *       existing root bone. It is resolved against the supplied {@link Skeleton}: PLAYER roots map
 *       to {@code head/body/left_arm/right_arm/left_leg/right_leg/custom}; ROOT_MODEL roots have no
 *       implied modern bone and only resolve when the skeleton exposes a matching name. A missing
 *       bone resolves to {@code -1}; the binding metadata is still retained.</li>
 *   <li>A copy binding ({@code createFrom != 0}) is the ROOT_INFO "new root from cube" case. The
 *       source cube is {@code cube/(createFrom - 10)}; when that bone exists in the skeleton its
 *       index is reported separately as {@code promotedCubeBoneIndex}. The plan does not re-parent
 *       the skeleton or fabricate a new root bone: the host owns that non-destructive reattachment
 *       (moving the cube's children and applying hidden / disableVanilla to the new root).</li>
 * </ul>
 *
 * <p>Upstream applies {@code pos}/{@code rotation} relative to the vanilla part's default pose
 * (or to the custom defaults when {@code disableVanilla} is set). Core has no vanilla part
 * geometry, so those default poses and the final host-space pose are deliberately left to the
 * host. For a copy binding upstream also adopts the source cube's current pos/rotation as the new
 * root's {@code posN}/{@code rotN}; the source cube pose is available from the skeleton and bind
 * pose, while {@link RootBinding#pos()} and {@link RootBinding#rotation()} preserve whatever
 * ROOT_INFO itself declared. The host must combine that with {@code hidden} and
 * {@code disableVanilla}, which apply to the new root rather than to an existing vanilla bone.
 */
public final class ModernRootPlan {
    /** Root class emitted for vanilla player parts. */
    public static final String PLAYER = "PLAYER";
    /** Root class emitted for standalone root models (cape, elytra, armor, ...). */
    public static final String ROOT_MODEL = "ROOT_MODEL";
    /**
     * Sentinel for "no source cube, ordinary root binding". It is the same zero sentinel upstream
     * uses ({@code createFrom == 0}), and is used when the optional JSON field is absent (or is
     * explicitly zero). Real Modern cube ids start at 10; zero never names a source cube.
     */
    public static final int NO_CREATE_FROM = 0;

    private static final List<String> PLAYER_ROOTS = List.of(
            "HEAD", "BODY", "LEFT_ARM", "RIGHT_ARM", "LEFT_LEG", "RIGHT_LEG", "CUSTOM_PART");
    private static final List<String> MODEL_ROOTS = List.of(
            "CAPE", "ELYTRA_LEFT", "ELYTRA_RIGHT", "ARMOR_HELMET", "ARMOR_BODY",
            "ARMOR_LEFT_ARM", "ARMOR_RIGHT_ARM", "ARMOR_LEGGINGS_BODY", "ARMOR_LEFT_LEG",
            "ARMOR_RIGHT_LEG", "ARMOR_LEFT_FOOT", "ARMOR_RIGHT_FOOT");

    /**
     * One ROOT_INFO declaration. Names are validated against the pinned upstream enums and stored
     * in canonical upper-case ({@code rootClass} is {@code PLAYER} or {@code ROOT_MODEL}).
     *
     * <p>{@code pos} and {@code rotation} are always three finite numbers, defensively copied on
     * construction and cloned by the accessors. They retain the codec's units: pixels for
     * {@code pos}, radians for {@code rotation}. {@code createFrom} is
     * {@link #NO_CREATE_FROM} (0) for an ordinary root, otherwise the non-negative source cube id;
     * {@link #isCopy()} reports whether a copy binding exists.
     */
    public record RootBinding(String root, String rootClass, boolean hidden, boolean disableVanilla,
                              double[] pos, double[] rotation, int createFrom) {
        public RootBinding {
            rootClass = canonicalRootClass(rootClass);
            root = canonicalRoot(rootClass, root);
            pos = finiteVector(pos, "pos");
            rotation = finiteVector(rotation, "rotation");
            if (createFrom < 0) {
                throw new IllegalArgumentException(
                        "createFrom must be a non-negative cube id; " + NO_CREATE_FROM + " denotes an ordinary root");
            }
        }

        /** True when this declaration creates a root from a source cube. */
        public boolean isCopy() {
            return createFrom != NO_CREATE_FROM;
        }

        /** @return a fresh copy of the three pos components in codec units (pixels). */
        @Override public double[] pos() {
            return pos.clone();
        }

        /** @return a fresh copy of the three rotation components in codec units (radians). */
        @Override public double[] rotation() {
            return rotation.clone();
        }

        /** @return the pos component on {@code axis} (0=x, 1=y, 2=z), in codec pixels. */
        public double pos(int axis) {
            return pos[Objects.checkIndex(axis, 3)];
        }

        /** @return the rotation component on {@code axis} (0=x, 1=y, 2=z), in codec radians. */
        public double rotation(int axis) {
            return rotation[Objects.checkIndex(axis, 3)];
        }

        @Override public boolean equals(Object other) {
            return other instanceof RootBinding binding
                    && root.equals(binding.root)
                    && rootClass.equals(binding.rootClass)
                    && hidden == binding.hidden
                    && disableVanilla == binding.disableVanilla
                    && Arrays.equals(pos, binding.pos)
                    && Arrays.equals(rotation, binding.rotation)
                    && createFrom == binding.createFrom;
        }

        @Override public int hashCode() {
            int result = Objects.hash(root, rootClass, hidden, disableVanilla, createFrom);
            result = 31 * result + Arrays.hashCode(pos);
            return 31 * result + Arrays.hashCode(rotation);
        }

        @Override public String toString() {
            return "RootBinding[root=" + root + ", rootClass=" + rootClass
                    + ", hidden=" + hidden + ", disableVanilla=" + disableVanilla
                    + ", pos=" + Arrays.toString(pos) + ", rotation=" + Arrays.toString(rotation)
                    + ", createFrom=" + createFrom + "]";
        }
    }

    /**
     * Binding resolved against the skeleton supplied at parse time.
     *
     * @param binding the declaration, in canonical form
     * @param boneIndex for an ordinary binding, the existing mapped root bone index or -1;
     *                  always -1 for a cube-root binding (no such new root bone exists yet)
     * @param cubeRoot true iff {@code binding.isCopy()}; the host must promote the source cube
     *                 under a newly created root for the declared root type instead of using an
     *                 existing mapped root bone
     * @param promotedCubeBoneIndex for a cube-root binding, the existing
     *                             {@code cube/(createFrom - 10)} bone index or -1 when
     *                             {@code createFrom < 10}, the cube bone is absent, or the plan
     *                             was parsed without a skeleton; always -1 for ordinary bindings
     */
    public record ResolvedRoot(RootBinding binding, int boneIndex, boolean cubeRoot,
                               int promotedCubeBoneIndex) {
        public ResolvedRoot {
            if (binding == null) throw new IllegalArgumentException("binding must not be null");
            if (boneIndex < -1) throw new IllegalArgumentException("boneIndex must be -1 or non-negative");
            if (promotedCubeBoneIndex < -1) {
                throw new IllegalArgumentException("promotedCubeBoneIndex must be -1 or non-negative");
            }
            if (cubeRoot != binding.isCopy()) {
                throw new IllegalArgumentException("cubeRoot must agree with binding.createFrom");
            }
            if (cubeRoot && boneIndex != -1) {
                throw new IllegalArgumentException("cube-root binding has no existing mapped root bone; boneIndex must be -1");
            }
            if (!cubeRoot && promotedCubeBoneIndex != -1) {
                throw new IllegalArgumentException("ordinary root binding cannot promote a cube");
            }
        }

        /** True when the relevant existing bone index (mapped root or promoted cube) was found. */
        public boolean resolved() {
            return cubeRoot ? promotedCubeBoneIndex >= 0 : boneIndex >= 0;
        }
    }

    private final List<RootBinding> bindings;
    private final List<ResolvedRoot> resolvedRoots;

    private ModernRootPlan(List<RootBinding> bindings, Skeleton skeleton) {
        this.bindings = List.copyOf(bindings);
        var resolved = new ArrayList<ResolvedRoot>(this.bindings.size());
        for (var binding : this.bindings) resolved.add(resolveBinding(binding, skeleton));
        this.resolvedRoots = List.copyOf(resolved);
    }

    /**
     * Parses {@code document.metadata().rootInfo} and resolves bindings against
     * {@code document.skeleton()}. A missing {@code rootInfo} yields an empty plan.
     */
    public static ModernRootPlan parse(ModelDocument document) {
        if (document == null) throw new IllegalArgumentException("document must not be null");
        return parse(document.metadata(), document.skeleton());
    }

    /**
     * Parses {@code metadata.rootInfo} without a skeleton. Bindings remain available, but every
     * bone lookup (mapped roots and promoted cubes) resolves to -1.
     */
    public static ModernRootPlan parse(JsonObject metadata) {
        return parse(metadata, null);
    }

    /**
     * Parses {@code metadata.rootInfo} and resolves it against {@code skeleton}. A null skeleton
     * keeps all resolutions unresolved (-1), matching {@link #parse(JsonObject)}.
     *
     * @throws IllegalArgumentException if metadata or any entry is malformed; messages name the
     *                                  offending JSON path and field
     */
    public static ModernRootPlan parse(JsonObject metadata, Skeleton skeleton) {
        if (metadata == null) throw new IllegalArgumentException("metadata must not be null");
        JsonValue raw = metadata.get("rootInfo");
        if (raw == null) return new ModernRootPlan(List.of(), skeleton);
        if (!(raw instanceof JsonArray array)) {
            throw new IllegalArgumentException("metadata.rootInfo must be a JsonArray");
        }
        List<JsonValue> entries = array.values();
        var parsed = new ArrayList<RootBinding>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            String path = "metadata.rootInfo[" + i + "]";
            if (!(entries.get(i) instanceof JsonObject object)) {
                throw new IllegalArgumentException(path + " must be a JsonObject");
            }
            parsed.add(parseBinding(object, path));
        }
        return new ModernRootPlan(parsed, skeleton);
    }

    /** ROOT_INFO bindings in declaration order; the returned list is immutable. */
    public List<RootBinding> bindings() {
        return bindings;
    }

    /** Resolved bindings in the same order; the returned list is immutable. */
    public List<ResolvedRoot> resolvedRoots() {
        return resolvedRoots;
    }

    /** @throws IndexOutOfBoundsException unless {@code 0 <= index < size()} */
    public ResolvedRoot resolve(int index) {
        return resolvedRoots.get(index);
    }

    /** Convenience for {@code resolve(index).boneIndex()}. */
    public int boneIndex(int index) {
        return resolve(index).boneIndex();
    }

    /** Convenience for {@code resolve(index).promotedCubeBoneIndex()}. */
    public int promotedCubeBoneIndex(int index) {
        return resolve(index).promotedCubeBoneIndex();
    }

    public int size() {
        return bindings.size();
    }

    public boolean isEmpty() {
        return bindings.isEmpty();
    }

    @Override public boolean equals(Object other) {
        return other instanceof ModernRootPlan plan
                && bindings.equals(plan.bindings)
                && resolvedRoots.equals(plan.resolvedRoots);
    }

    @Override public int hashCode() {
        return Objects.hash(bindings, resolvedRoots);
    }

    @Override public String toString() {
        return "ModernRootPlan" + resolvedRoots;
    }

    private static RootBinding parseBinding(JsonObject object, String path) {
        String root = requiredString(object, "root", path);
        String rootClass = requiredString(object, "rootClass", path);
        boolean hidden = requiredBoolean(object, "hidden", path);
        boolean disableVanilla = requiredBoolean(object, "disableVanilla", path);
        double[] pos = requiredVector(object, "pos", path);
        double[] rotation = requiredVector(object, "rotation", path);
        int createFrom = optionalCreateFrom(object, path);
        try {
            return new RootBinding(root, rootClass, hidden, disableVanilla, pos, rotation, createFrom);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(path + ": " + invalid.getMessage(), invalid);
        }
    }

    private static String requiredString(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonString value)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonString");
        }
        return value.value();
    }

    private static boolean requiredBoolean(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonBoolean value)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonBoolean");
        }
        return value.value();
    }

    private static double[] requiredVector(JsonObject object, String field, String path) {
        JsonValue raw = object.get(field);
        if (raw == null) throw new IllegalArgumentException(path + "." + field + " is required");
        if (!(raw instanceof JsonArray array)) {
            throw new IllegalArgumentException(path + "." + field + " must be a JsonArray of three finite numbers");
        }
        List<JsonValue> values = array.values();
        if (values.size() != 3) {
            throw new IllegalArgumentException(path + "." + field
                    + " must contain exactly 3 components, got " + values.size());
        }
        double[] result = new double[3];
        for (int i = 0; i < 3; i++) {
            if (!(values.get(i) instanceof JsonNumber number)) {
                throw new IllegalArgumentException(path + "." + field + "[" + i + "] must be a JsonNumber");
            }
            double value = number.value();
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException(path + "." + field + "[" + i + "] must be finite");
            }
            result[i] = value;
        }
        return result;
    }

    private static int optionalCreateFrom(JsonObject object, String path) {
        JsonValue raw = object.get("createFrom");
        if (raw == null) return NO_CREATE_FROM;
        if (!(raw instanceof JsonNumber number)) {
            throw new IllegalArgumentException(path + ".createFrom must be an integer JsonNumber when present");
        }
        double value = number.value();
        if (!Double.isFinite(value) || value != Math.rint(value) || value < 0 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(path
                    + ".createFrom must be a non-negative 32-bit integer JsonNumber, got " + value);
        }
        return (int) value;
    }

    private static String canonicalRootClass(String rootClass) {
        if (rootClass == null) throw new IllegalArgumentException("rootClass must not be null");
        if (rootClass.isBlank()) throw new IllegalArgumentException("rootClass must not be blank");
        String canonical = rootClass.toUpperCase(Locale.ROOT);
        if (!PLAYER.equals(canonical) && !ROOT_MODEL.equals(canonical)) {
            throw new IllegalArgumentException(
                    "rootClass must be " + PLAYER + " or " + ROOT_MODEL + ", got '" + rootClass + "'");
        }
        return canonical;
    }

    private static String canonicalRoot(String rootClass, String root) {
        if (root == null) throw new IllegalArgumentException("root must not be null");
        if (root.isBlank()) throw new IllegalArgumentException("root must not be blank");
        String canonical = root.toUpperCase(Locale.ROOT);
        List<String> allowed = PLAYER.equals(rootClass) ? PLAYER_ROOTS : MODEL_ROOTS;
        if (!allowed.contains(canonical)) {
            throw new IllegalArgumentException(
                    "root '" + root + "' is not one of the " + rootClass + " roots " + allowed);
        }
        return canonical;
    }

    private static double[] finiteVector(double[] values, String field) {
        if (values == null) throw new IllegalArgumentException(field + " must not be null");
        if (values.length != 3) {
            throw new IllegalArgumentException(field + " must contain exactly 3 components, got " + values.length);
        }
        for (int i = 0; i < 3; i++) {
            if (!Double.isFinite(values[i])) {
                throw new IllegalArgumentException(field + "[" + i + "] must be finite");
            }
        }
        return values.clone();
    }

    private static ResolvedRoot resolveBinding(RootBinding binding, Skeleton skeleton) {
        if (binding.isCopy()) {
            return new ResolvedRoot(binding, -1, true, cubeBoneIndex(skeleton, binding.createFrom()));
        }
        return new ResolvedRoot(binding, ordinaryRootBoneIndex(binding, skeleton), false, -1);
    }

    private static int ordinaryRootBoneIndex(RootBinding binding, Skeleton skeleton) {
        if (skeleton == null) return -1;
        List<String> names = skeleton.names();
        if (PLAYER.equals(binding.rootClass())) {
            String bone = switch (binding.root()) {
                case "HEAD" -> "head";
                case "BODY" -> "body";
                case "LEFT_ARM" -> "left_arm";
                case "RIGHT_ARM" -> "right_arm";
                case "LEFT_LEG" -> "left_leg";
                case "RIGHT_LEG" -> "right_leg";
                case "CUSTOM_PART" -> "custom";
                default -> throw new IllegalStateException("Validated PLAYER root cannot be mapped: " + binding.root());
            };
            return names.indexOf(bone);
        }
        // RootModelType names (cape, elytra, armor, ...) have no implied modern bone. If the
        // skeleton happens to expose the same name, that spelling is accepted case-insensitively;
        // exact match, then lower-case, then a general case-insensitive scan keep the lookup stable.
        int exact = names.indexOf(binding.root());
        if (exact >= 0) return exact;
        int lower = names.indexOf(binding.root().toLowerCase(Locale.ROOT));
        if (lower >= 0) return lower;
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equalsIgnoreCase(binding.root())) return i;
        }
        return -1;
    }

    private static int cubeBoneIndex(Skeleton skeleton, int createFrom) {
        if (skeleton == null || createFrom == NO_CREATE_FROM) return -1;
        long cube = (long) createFrom - 10L;
        if (cube < 0) return -1;
        return skeleton.names().indexOf("cube/" + cube);
    }
}
