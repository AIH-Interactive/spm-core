package dev.spm.core.format.cpm;

import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.IOException;
import java.util.*;

/**
 * Projects tom5454 CPM editor animation files into the neutral registry shape emitted by
 * {@link ModernAnimationCodec}. Editor frames store positions in model pixels and rotations in
 * degrees; binary animation channels store pixels and radians. Colors are stored as 0..255 triples.
 * Missing frame fields remain neutral until a channel has data in another frame; that channel then
 * uses zero for the missing samples. No pose interpolation or rendering happens here.
 */
final class ModernProjectAnimations {
    private static final String DIRECTORY = "animations/";
    private static final List<String> CHANNEL_GROUPS = List.of("pos", "rotation", "color", "scale");

    private final BoundedJson.Quota quota;
    private final Map<Long, Integer> storeIds;
    private final int cubeCount;
    private final List<JsonValue> animations = new ArrayList<>();
    private final List<JsonValue> triggers = new ArrayList<>();
    private final Map<String, Integer> gestureValues = new HashMap<>();
    private final Map<String, Integer> layerParameters = new HashMap<>();
    private final Map<String, Integer> groupValues = new HashMap<>();
    private final Map<String, Integer> groupOptionCounts = new HashMap<>();

    private ModernProjectAnimations(BoundedJson.Quota quota, Map<Long, Integer> storeIds, int cubeCount) {
        this.quota = quota;
        this.storeIds = storeIds;
        this.cubeCount = cubeCount;
    }

    /**
     * Returns null when the archive has no recognised animation, so animation-free project metadata
     * stays identical to the original config.json object. Only direct children of animations/ are
     * author animations; anim_enc.json (skin-layer defaults) is retained by the archive, not here.
     */
    static JsonObject decode(Map<String, byte[]> files, JsonObject config, BoundedJson.Quota quota) throws IOException {
        var storeIds = new HashMap<Long, Integer>();
        var ambiguous = new HashSet<Long>();
        int[] cubes = {0};
        for (JsonValue raw : StaticBoxes.list(config, "elements")) {
            quota.cancellation.check();
            indexChildren(StaticBoxes.object(raw), storeIds, ambiguous, cubes, quota);
        }
        var names = new ArrayList<String>();
        for (String name : files.keySet()) if (isAnimation(name)) names.add(name);
        Collections.sort(names);
        var reader = new ModernProjectAnimations(quota, storeIds, cubes[0]);
        for (String name : names) {
            quota.cancellation.check();
            // Only v_/c_/g_ are CPM animations. Other JSON under animations/ was retained by the
            // archive but is not author animation data and must not affect an import.
            String stem = name.substring(DIRECTORY.length(), name.length() - 5);
            int separator = stem.indexOf('_');
            if (separator != 1) continue;
            char tag = stem.charAt(0);
            if (tag != 'v' && tag != 'c' && tag != 'g') continue;
            JsonObject data = BoundedJson.readCpm(files.get(name), quota);
            reader.add(stem, data);
        }
        return reader.animations.isEmpty() ? null : reader.registry();
    }

    private static boolean isAnimation(String name) {
        if (!name.startsWith(DIRECTORY) || !name.toLowerCase(Locale.ROOT).endsWith(".json")) return false;
        String rest = name.substring(DIRECTORY.length());
        return rest.length() > 5 && rest.indexOf('/') < 0;
    }

    /** Mirrors CpmProjectAdapter.children: only custom/cube children enter the cube-id sequence. */
    private static void indexChildren(JsonObject node, Map<Long, Integer> storeIds, Set<Long> ambiguous,
                                      int[] cubes, BoundedJson.Quota quota) throws IOException {
        for (JsonValue raw : StaticBoxes.list(node, "children")) {
            quota.cancellation.check();
            JsonObject child = StaticBoxes.object(raw);
            int cube = cubes[0]++;
            if (child.get("storeID") instanceof JsonNumber n) {
                double value = n.value();
                long id = (long) value;
                if ((double) id == value) {
                    if (!ambiguous.contains(id)) {
                        Integer previous = storeIds.putIfAbsent(id, cube);
                        if (previous != null) {
                            storeIds.remove(id);
                            ambiguous.add(id);
                        }
                    }
                }
            }
            indexChildren(child, storeIds, ambiguous, cubes, quota);
        }
    }

    private JsonObject registry() {
        var root = new LinkedHashMap<String, JsonValue>();
        root.put("animations", new JsonArray(animations));
        root.put("triggers", new JsonArray(triggers));
        root.put("staged", new JsonArray(List.of()));
        root.put("blank", new JsonNumber(0));
        root.put("reset", new JsonNumber(0));
        root.put("profile", new JsonString(""));
        root.put("gestureButtons", new JsonArray(List.of()));
        root.put("parameters", new JsonArray(List.of()));
        return new JsonObject(root);
    }

    /** Returns the new trigger id, or -1 when the filename prefix/pose is not an upstream animation. */
    private int trigger(String filename, JsonObject data) {
        int separator = filename.indexOf('_');
        if (separator <= 0) return -1;
        String prefix = filename.substring(0, separator);
        String rest = filename.substring(separator + 1);
        String displayName = data.get("name") instanceof JsonString s ? s.value() : "Unnamed";
        String kind, pose = null, type;
        int parameter = 0, value = 0;
        boolean layerControl = false, bitMask = false, parameterInterpolate = false;
        switch (prefix) {
            case "v" -> {
                String lower = rest.toLowerCase(Locale.ROOT);
                String matched = null;
                for (String candidate : ModernAnimationCodec.VANILLA_POSES) {
                    if (lower.startsWith(candidate.toLowerCase(Locale.ROOT))) {
                        matched = candidate;
                        break;
                    }
                }
                if (matched == null) return -1;
                kind = "builtin";
                pose = matched;
                type = "POSE";
                parameter = -1;
            }
            case "c" -> {
                kind = "custom";
                type = "CUSTOM_POSE";
                pose = "CUSTOM:" + displayName;
                layerControl = flag(data, "layerControlled", true);
            }
            case "g" -> {
                kind = "named";
                String clean;
                if (displayName.startsWith("$layer$")) {
                    type = "LAYER";
                    clean = displayName.substring("$layer$".length());
                } else if (displayName.startsWith("$value$")) {
                    type = "VALUE_LAYER";
                    clean = displayName.substring("$value$".length());
                } else if (displayName.startsWith("$pre$")) {
                    type = "SETUP";
                    clean = displayName.substring("$pre$".length());
                } else if (displayName.startsWith("$post$")) {
                    type = "FINISH";
                    clean = displayName.substring("$post$".length());
                } else {
                    type = "GESTURE";
                    clean = displayName;
                }
                layerControl = flag(data, "layerControlled", true);
                switch (type) {
                    case "GESTURE" -> {
                        parameter = 1;
                        int id = gestureValues.size();
                        value = gestureValues.computeIfAbsent(clean, ignored -> id);
                    }
                    case "VALUE_LAYER" -> {
                        int id = layerParameters.size();
                        parameter = layerParameters.computeIfAbsent("value:" + clean, ignored -> id);
                        parameterInterpolate = flag(data, "interpolateVal", true);
                    }
                    case "LAYER" -> {
                        String group = data.get("group") instanceof JsonString s ? s.value() : "";
                        int id = layerParameters.size();
                        if (!group.isEmpty()) {
                            parameter = layerParameters.computeIfAbsent("group:" + group, ignored -> id);
                            value = groupValues.computeIfAbsent(group + '\0' + clean,
                                    ignored -> groupOptionCounts.merge(group, 1, Integer::sum));
                        } else {
                            parameter = layerParameters.computeIfAbsent("layer:" + clean, ignored -> id);
                            bitMask = true;
                            value = 1;
                        }
                    }
                    default -> { }
                }
            }
            default -> { return -1; }
        }
        int id = triggers.size();
        var fields = new LinkedHashMap<String, JsonValue>();
        fields.put("id", new JsonNumber(id));
        fields.put("kind", new JsonString(kind));
        if (pose != null) fields.put("pose", new JsonString(pose));
        fields.put("animationType", new JsonString(type));
        fields.put("parameter", new JsonNumber(parameter));
        fields.put("value", new JsonNumber(value));
        fields.put("gid", new JsonNumber(-1));
        fields.put("looping", new JsonBoolean(flag(data, "loop", false)));
        fields.put("layerControl", new JsonBoolean(layerControl));
        fields.put("bitMask", new JsonBoolean(bitMask));
        fields.put("parameterInterpolate", new JsonBoolean(parameterInterpolate));
        fields.put("mustFinish", new JsonBoolean(flag(data, "mustFinish", false)));
        triggers.add(new JsonObject(fields));
        return id;
    }

    private void add(String filename, JsonObject data) throws IOException {
        int trigger = trigger(filename, data);
        if (trigger < 0) return;
        List<JsonValue> frames = data.get("frames") instanceof JsonArray a ? a.values() : List.of();
        int frameCount = frames.size();
        var samplesByCube = new LinkedHashMap<Integer, List<Sample>>();
        for (int frameIndex = 0; frameIndex < frameCount; frameIndex++) {
            quota.cancellation.check();
            if (!(frames.get(frameIndex) instanceof JsonObject frame)
                    || !(frame.get("components") instanceof JsonArray components)) continue;
            int ordinal = 0;
            for (JsonValue raw : components.values()) {
                int position = ordinal++;
                if (!(raw instanceof JsonObject component)) continue;
                Integer cube = resolveCube(component, position);
                if (cube == null) continue;
                var samples = samplesByCube.get(cube);
                if (samples == null) {
                    samples = new ArrayList<>(Collections.nCopies(frameCount, (Sample) null));
                    samplesByCube.put(cube, samples);
                }
                samples.set(frameIndex, Sample.parse(component));
            }
        }
        String interpolation = interpolation(data);
        var channels = new ArrayList<JsonValue>();
        int nextChannel = 0;
        for (var entry : samplesByCube.entrySet()) {
            int cubeId = 10 + entry.getKey();
            var samples = entry.getValue();
            boolean[] present = new boolean[CHANNEL_GROUPS.size()];
            boolean hasVisible = false;
            for (Sample sample : samples) {
                if (sample == null) continue;
                for (int group = 0; group < present.length; group++) present[group] |= sample.has(group);
                hasVisible |= sample.hasVisible();
            }
            for (int nameIndex = 0; nameIndex < 12; nameIndex++) {
                String name = ModernAnimationCodec.CHANNELS.get(nameIndex);
                int group = nameIndex / 3, axis = nameIndex % 3;
                var fields = new LinkedHashMap<String, JsonValue>();
                fields.put("id", new JsonNumber(nextChannel++));
                fields.put("name", new JsonString(name));
                fields.put("cube", new JsonNumber(cubeId));
                fields.put("interpolator", new JsonString(interpolation));
                if (present[group]) {
                    quota.charge(64L + 8L * frameCount);
                    var values = new ArrayList<JsonValue>(frameCount);
                    for (Sample sample : samples) {
                        double value = sample == null || !sample.has(group) ? 0 : sample.values[group][axis];
                        values.add(new JsonNumber(value));
                    }
                    fields.put("frames", new JsonArray(values));
                }
                channels.add(new JsonObject(fields));
            }
            var visible = new LinkedHashMap<String, JsonValue>();
            visible.put("id", new JsonNumber(nextChannel++));
            visible.put("name", new JsonString("visible"));
            visible.put("cube", new JsonNumber(cubeId));
            if (hasVisible) {
                quota.charge(64L + frameCount);
                var values = new ArrayList<JsonValue>(frameCount);
                for (Sample sample : samples) {
                    values.add(new JsonBoolean(sample != null && sample.hasVisible() && sample.visible));
                }
                visible.put("frames", new JsonArray(values));
            }
            channels.add(new JsonObject(visible));
        }
        var animation = new LinkedHashMap<String, JsonValue>();
        animation.put("trigger", new JsonNumber(trigger));
        animation.put("priority", new JsonNumber(integer(data, "priority", 0)));
        animation.put("duration", new JsonNumber(integer(data, "duration", 0)));
        animation.put("additive", new JsonBoolean(flag(data, "additive", false)));
        animation.put("channels", new JsonArray(channels));
        animations.add(new JsonObject(animation));
    }

    private Integer resolveCube(JsonObject component, int ordinal) {
        JsonValue raw = component.get("storeID");
        if (raw instanceof JsonNumber) {
            double value = ((JsonNumber) raw).value();
            long id = (long) value;
            return (double) id == value ? storeIds.get(id) : null;
        }
        return ordinal < cubeCount ? ordinal : null;
    }

    private static String interpolation(JsonObject data) {
        if (!(data.get("interpolator") instanceof JsonString s)) return "POLY_LOOP";
        String wanted = compact(s.value());
        for (String candidate : ModernAnimationCodec.INTERPOLATORS) {
            if (compact(candidate).equals(wanted)) return candidate;
        }
        return "POLY_LOOP";
    }

    private static String compact(String value) {
        var out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c)) out.append(Character.toUpperCase(c));
        }
        return out.toString();
    }

    private static int integer(JsonObject obj, String key, int fallback) {
        return obj.get(key) instanceof JsonNumber n ? (int) n.value() : fallback;
    }

    private static boolean flag(JsonObject obj, String key, boolean fallback) {
        JsonValue value = obj.get(key);
        if (value instanceof JsonBoolean b) return b.value();
        if (value instanceof JsonNumber n) return n.value() != 0;
        return fallback;
    }

    private static final class Sample {
        final double[][] values;
        final Boolean visible;

        Sample(double[][] values, Boolean visible) {
            this.values = values;
            this.visible = visible;
        }

        boolean has(int group) { return values[group] != null; }
        boolean hasVisible() { return visible != null; }

        static Sample parse(JsonObject component) {
            double[] pos = vector(component, "pos");
            double[] rotation = vector(component, "rotation");
            if (rotation != null) for (int axis = 0; axis < rotation.length; axis++) rotation[axis] = Math.toRadians(rotation[axis]);
            double[] color = color(component);
            double[] scale = vector(component, "scale");
            Boolean visible = null;
            if (component.get("show") instanceof JsonBoolean b) visible = b.value();
            else if (component.get("show") instanceof JsonNumber n) visible = n.value() != 0;
            return new Sample(new double[][]{pos, rotation, color, scale}, visible);
        }

        /** Null when the whole field is absent/not an object; present components default missing axes to zero. */
        private static double[] vector(JsonObject component, String field) {
            if (!(component.get(field) instanceof JsonObject vector)) return null;
            var result = new double[3];
            String[] axes = {"x", "y", "z"};
            for (int axis = 0; axis < axes.length; axis++) {
                if (vector.get(axes[axis]) instanceof JsonNumber n) result[axis] = n.value();
            }
            return result;
        }

        private static double[] color(JsonObject component) {
            if (!(component.get("color") instanceof JsonString text)) return null;
            String hex = text.value().trim();
            if (hex.startsWith("#")) hex = hex.substring(1);
            if (hex.isEmpty() || hex.length() > 8) return null;
            long rgb = 0;
            for (int i = 0; i < hex.length(); i++) {
                int digit = Character.digit(hex.charAt(i), 16);
                if (digit < 0) return null;
                rgb = (rgb << 4) | digit;
            }
            return new double[]{(rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff};
        }
    }
}
