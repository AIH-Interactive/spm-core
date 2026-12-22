package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.*;
import java.util.*;

/**
 * Decodes the legacy Modern (tom5454 CPM) ANIMATION_DATA payload (model block kind 10) into the
 * same neutral metadata shape emitted by {@link ModernAnimationCodec} for ANIMATION_NEW.
 *
 * <p>The wire stream is a sequence of one-byte tags (the upstream {@code Type} enum ordinals).
 * Each non-END tag is followed by a length-delimited object block. Upstream terminates the stream
 * with the bare END ordinal byte; a framed zero-length END block (as used by ANIMATION_NEW) is
 * tolerated as well. No interpolation or pose evaluation happens here.
 *
 * <p>Trigger mapping follows tom5454/CustomPlayerModels@8cdeda4:
 * {@code ModelPartAnimation.apply} (deprecated ANIMATION_DATA path) builds
 * {@code LegacyAnimationParser.Gesture} values and {@code LegacyAnimationParser.register} compiles
 * them into the same {@code AnimationTrigger} subclasses used by ANIMATION_NEW:
 * <ul>
 *   <li>GESTURE: {@code GestureTrigger(..., gid, gid, isLoop, mustFinish)}. Both the gesture
 *       value and gid are the single tag 8/19 {@code rd.gid} byte; when no encoding was written
 *       {@code ResolvedData.gid} / {@code Gesture.gid} stay -1 (upstream only overwrites with
 *       a gid != -1).</li>
 *   <li>LAYER: {@code LayerTrigger(..., parameter, 1, true, mustFinish)}. The parameter is the
 *       sequence slot assigned by {@code LegacyAnimationParser.addGesture}: the first
 *       non-staged {@code isLayer()} animation (LAYER or VALUE_LAYER, in stream encounter order)
 *       gets slot 2, the next slot 3, etc. Value is 1, the bit mask is enabled. Every LAYER is
 *       it its own {@code BoolParameterToggleButtonData} (mask 1) in this legacy path;
 *       {@code Group} registration is the only multi-bit path (not reachable from the binary
 *       ANIMATION_DATA reader, which never sets entry ids) and does not change the mask here.</li>
 *   <li>VALUE_LAYER: {@code ValueTrigger(..., parameter, maxValue == 0 ? true : interpolateVal)}.
 *       The default sync byte is the signed tag 13 {@code FORMAT_DATA_LAYER_DEFAULT} value stored
 *       in the generated parameter array ({@code sync[parameter] = g.defVal}); tag 21 supplies
 *       {@code interpolateVal} and the signed {@code maxValue}. The resulting parameter table is
 *       emitted as {@code parameterDefaults} (zero padded to 256, as ModernAnimation.parse reads).</li>
 *   <li>CUSTOM_POSE: the pose id is not the animation id. Upstream {@code LegacyAnimationParser}
 *       allocates ggid-like sequential ids (2,3,...) for layer-capable custom poses (starting at 2,
 *       only for those with ENCODING; see sample).</li>
 * </ul>
 * The legacy staged path is name based ({@code finishLoading()}) and is not synthesized here.
 */
final class ModernLegacyAnimationCodec {
    private static final int END = 0, POSE = 1, GESTURE = 2, ANIMATION_DATA_ROTATION = 3,
            ANIMATION_DATA_POS = 4, ANIMATION_DATA_VIS = 5, ANIMATION_DATA_COLOR = 6,
            ANIMATION_INFO = 7, ENCODING = 8, CTRL_IDS = 9, ANIMATION_DATA_EXTRA = 10,
            ANIMATION_DATA_INTERPOLATION = 11, ANIMATION_DATA_SCALE = 12,
            ANIMATION_DATA_LAYER_DEFAULT = 13, ANIMATION_DATA_ORDER = 14,
            ANIMATION_DATA_IS_PROPERTY = 15, ANIMATION_DATA_GROUP = 16,
            MODEL_PROFILES_ID = 17, ANIMATION_DATA_COMMAND = 18, ANIMATION_DATA_ENC = 19,
            ANIMATION_MUST_FINISH = 20, ANIMATION_SLIDER_OPT = 21, ANIMATION_BUTTON_HIDDEN = 22;
    private static final int MAX_BLOCK = 16 << 20;
    // IOHelper.readFloat2: din.readShort() / (float) (Short.MAX_VALUE / Vec3f.MAX_POS).
    private static final float POSITION_DIVISOR = 682f;

    private final BoundedJson.Quota quota;
    private final CancellationToken token;

    ModernLegacyAnimationCodec(BoundedJson.Quota quota, CancellationToken token) {
        this.quota = quota;
        this.token = token;
    }

    /** One legacy header (POSE or GESTURE) and the arrays filled by ANIMATION_INFO/data blocks. */
    private static final class ResolvedData {
        String kind, pose, animationType;
        boolean additive, looping, layerControl, mustFinish;
        boolean bitMask, parameterInterpolate, command, isProperty, sliderInterpolate;
        boolean hasDefaultValue, hasSliderOptions;
        int gid = -1, priority, duration, frames;
        int parameter = -1, value;
        int defaultValue, maxValue;
        String interpolator = ModernAnimationCodec.INTERPOLATORS.get(0), rawName, group = "";
        int order;
        int[] components;
        float[][][] pos, rot, scale, color; // [component][axis][frame]
        boolean[][] show;                    // [component][frame]

        void allocate(int count) {
            components = new int[count];
            pos = new float[count][][];
            rot = new float[count][][];
            scale = new float[count][][];
            color = new float[count][][];
            show = new boolean[count][];
        }
    }

    JsonObject decode(byte[] bytes) throws IOException {
        var parsed = new LinkedHashMap<Integer, ResolvedData>();
        int blank = 0, reset = 0, guard = 0;
        String profile = "";
        boolean ended = false;
        var in = new ModernBlocks(bytes);
        while (in.remaining() > 0) {
            token.check();
            if (++guard > quota.policy.maxEntries()) throw new IOException("Too many legacy Modern animation tags");
            quota.charge(128);
            int tag = in.u8();
            // ModelPartAnimation stops at the END enum ordinal before reading a block header.
            // Also tolerate the newer stream's framed zero-length END (tag 0 + varint 0), but do
            // not silently accept anything else after the terminator.
            if (tag == END) {
                if (in.remaining() > 0) {
                    int length = in.integer();
                    if (length != 0 || in.remaining() != 0)
                        throw new IOException("Trailing bytes after legacy Modern animation END");
                }
                ended = true;
                break;
            }
            // ModernBlocks.integer() rejects unsigned values above Integer.MAX_VALUE and block()
            // rejects a declared length that is negative, above MAX_BLOCK, or past the payload end.
            ModernBlocks block = in.block(MAX_BLOCK);
            switch (tag) {
                case POSE -> {
                    int ordinal = block.u8();
                    if (ordinal >= ModernAnimationCodec.VANILLA_POSES.size())
                        throw new IOException("Unknown legacy VanillaPose ordinal " + ordinal);
                    int id = block.u8();
                    int flags = block.u8();
                    var rd = new ResolvedData();
                    if (ordinal == 0) {
                        rd.kind = "custom";
                        rd.animationType = "CUSTOM_POSE";
                        rd.pose = text(block);
                    } else {
                        rd.kind = "builtin";
                        rd.animationType = "POSE";
                        rd.pose = ModernAnimationCodec.VANILLA_POSES.get(ordinal);
                    }
                    rd.additive = (flags & 1) != 0;
                    rd.looping = true;
                    parsed.put(id, rd);
                    block.end();
                }
                case GESTURE -> {
                    int id = block.u8();
                    String name = text(block);
                    int flags = block.u8();
                    var rd = new ResolvedData();
                    rd.kind = "gestureHeader";
                    rd.animationType = gestureType(name);
                    rd.rawName = name;
                    rd.additive = (flags & 1) != 0;
                    rd.looping = (flags & 2) != 0;
                    parsed.put(id, rd);
                    block.end();
                }
                case ANIMATION_INFO -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    int count = block.u8();
                    int frames = block.u8();
                    int duration = block.i16();
                    quota.charge(128L + 256L * count + 16L * frames * count);
                    int[] components = new int[count];
                    for (int i = 0; i < count; i++) {
                        token.check();
                        int cube = block.integer();
                        if (cube < 0) throw new IOException("Negative legacy animation cube id");
                        components[i] = cube;
                    }
                    block.end();
                    rd.allocate(count);
                    System.arraycopy(components, 0, rd.components, 0, count);
                    rd.frames = frames;
                    rd.duration = duration;
                }
                case ANIMATION_DATA_ROTATION -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    int cid = component(block, id, rd);
                    quota.charge(64L + 128L * rd.frames);
                    float[][] axes = new float[3][rd.frames];
                    for (int f = 0; f < rd.frames; f++) {
                        token.check();
                        for (int axis = 0; axis < 3; axis++) {
                            // IOHelper.readAngle: din.readShort() / 65535f * 2 * PI, narrowed to float.
                            axes[axis][f] = (float) (block.i16() / 65535f * 2 * Math.PI);
                        }
                    }
                    rd.rot[cid] = axes;
                    block.end();
                }
                case ANIMATION_DATA_POS, ANIMATION_DATA_SCALE -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    int cid = component(block, id, rd);
                    quota.charge(64L + 128L * rd.frames);
                    float[][] axes = new float[3][rd.frames];
                    for (int f = 0; f < rd.frames; f++) {
                        token.check();
                        for (int axis = 0; axis < 3; axis++) {
                            // IOHelper.readVec6b: signed big-endian short / 682 as float.
                            axes[axis][f] = block.i16() / POSITION_DIVISOR;
                        }
                    }
                    if (tag == ANIMATION_DATA_POS) rd.pos[cid] = axes;
                    else rd.scale[cid] = axes;
                    block.end();
                }
                case ANIMATION_DATA_COLOR -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    int cid = component(block, id, rd);
                    quota.charge(64L + 128L * rd.frames);
                    float[][] axes = new float[3][rd.frames];
                    for (int f = 0; f < rd.frames; f++) {
                        token.check();
                        for (int axis = 0; axis < 3; axis++) axes[axis][f] = block.u8();
                    }
                    rd.color[cid] = axes;
                    block.end();
                }
                case ANIMATION_DATA_VIS -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    int cid = component(block, id, rd);
                    quota.charge(64L + 24L * rd.frames);
                    boolean[] values = new boolean[rd.frames];
                    for (int f = 0; f < rd.frames; f += 8) {
                        token.check();
                        int bits = block.u8();
                        for (int j = 0; j < 8 && f + j < rd.frames; j++) values[f + j] = (bits & (1 << j)) != 0;
                    }
                    rd.show[cid] = values;
                    block.end();
                }
                case ENCODING, ANIMATION_DATA_ENC -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.gid = block.u8();
                    rd.layerControl = tag == ENCODING;
                    block.end();
                }
                case CTRL_IDS -> {
                    blank = block.u8();
                    reset = block.u8();
                    block.end();
                }
                case ANIMATION_DATA_EXTRA -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.priority = (byte) block.u8();
                    block.end();
                }
                case ANIMATION_DATA_INTERPOLATION -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    int ordinal = block.u8();
                    if (ordinal >= ModernAnimationCodec.INTERPOLATORS.size())
                        throw new IOException("Unknown legacy interpolator ordinal " + ordinal);
                    rd.interpolator = ModernAnimationCodec.INTERPOLATORS.get(ordinal);
                    block.end();
                }
                case MODEL_PROFILES_ID -> {
                    profile = text(block);
                    block.end();
                }
                case ANIMATION_MUST_FINISH -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.mustFinish = true;
                    block.end();
                }
                // Legacy-only editor fields. They are not part of ANIMATION_NEW's trigger record,
                // but the animation target values do consume layerDefault / slider options.
                case ANIMATION_SLIDER_OPT -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.sliderInterpolate = block.u8() != 0;      // IOHelper.readBoolean: u8 != 0
                    rd.maxValue = (byte) block.u8();             // IOHelper.readByte: signed
                    rd.hasSliderOptions = true;
                    block.end();
                }
                case ANIMATION_DATA_LAYER_DEFAULT -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.defaultValue = (byte) block.u8();         // IOHelper.readByte: signed byte
                    rd.hasDefaultValue = true;
                    block.end();
                }
                case ANIMATION_DATA_ORDER -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.order = (byte) block.u8();
                    block.end();
                }
                case ANIMATION_DATA_IS_PROPERTY -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.isProperty = true;
                    block.end();
                }
                case ANIMATION_DATA_COMMAND -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.command = true;
                    block.end();
                }
                case ANIMATION_BUTTON_HIDDEN -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    block.end();
                }
                case ANIMATION_DATA_GROUP -> {
                    int id = block.u8();
                    ResolvedData rd = parsed.get(id);
                    if (rd == null) continue;
                    rd.group = text(block);
                    block.end();
                }
                default -> {
                    // IOHelper.readEnum returns null for ordinals outside 0..22; the outer block is
                    // already length-framed, so unknown tags are skipped safely after validation.
                }
            }
        }
        if (!ended) throw new EOFException("Missing legacy Modern animation END tag");
        return toJson(parsed, blank, reset, profile);
    }

    /** Mirrors AnimationsLoaderV1.getType: the gesture kind is encoded as a name prefix. */
    private static String gestureType(String name) {
        if (name.startsWith("$layer$")) return "LAYER";
        if (name.startsWith("$value$")) return "VALUE_LAYER";
        if (name.startsWith("$pre$")) return "SETUP";
        if (name.startsWith("$post$")) return "FINISH";
        return "GESTURE";
    }

    private String text(ModernBlocks block) throws IOException {
        String value = block.text();
        quota.charge(64L + 4L * (value.length() + 1L));
        return value;
    }

    private static int component(ModernBlocks block, int id, ResolvedData rd) throws IOException {
        if (rd.components == null) throw new IOException("Legacy animation data before ANIMATION_INFO for id " + id);
        int cid = block.u8();
        if (cid >= rd.components.length) throw new IOException("Invalid legacy animation component " + cid + " for id " + id);
        return cid;
    }

    private JsonObject toJson(Map<Integer, ResolvedData> parsed, int blank, int reset, String profile) throws IOException {
        var animations = new ArrayList<JsonValue>();
        var triggers = new ArrayList<JsonValue>();

        // ModelPartAnimation.apply walks parsedData in HashMap iteration order; the parser gives
        // each non-staged LAYER / VALUE_LAYER Gesture a layer byte id starting at 2 in that order.
        // The integer keys hash to themselves: bucket 0..capacity-1, insertion order per bucket.
        var legacyOrder = legacyHashMapOrder(parsed.keySet());
        int nextLayerParameter = 2;
        var layerParameters = new LinkedHashMap<Integer,Integer>();
        for (int id : legacyOrder) {
            String type = parsed.get(id).animationType == null ? "" : parsed.get(id).animationType;
            if ("LAYER".equals(type) || "VALUE_LAYER".equals(type)) layerParameters.put(id, nextLayerParameter++);
        }
        // register() builds ParameterDetails from Gesture.defVal for every layer-capable gesture.
        // The sync table is a byte[]; expose each byte 0..255 (ModernAnimation parameterDefault).
        int[] parameterDefaults = new int[ModernAnimation.PARAMETER_TABLE_SIZE];
        for (int id : legacyOrder) {
            ResolvedData rd = parsed.get(id);
            Integer parameter = layerParameters.get(id);
            if (parameter == null) continue;
            parameterDefaults[parameter] = (rd.hasDefaultValue ? rd.defaultValue : 0) & 0xff;
            rd.parameter = parameter;
            rd.looping = true; // LayerTrigger/ValueTrigger call super(..., looping=true, ...)
            if ("LAYER".equals(rd.animationType)) {
                rd.value = 1; // LayerTrigger(..., id, mask=1, bitmask=true, mustFinish)
                rd.bitMask = true;
                rd.parameterInterpolate = false;
            } else {
                rd.value = 0;
                rd.mustFinish = false; // ValueTrigger has no value/mask/must-finish
                // ValueTrigger(..., maxValue == 0 ? true : interpolateVal): only this trigger
                // kind consumes the tag 21 editor flags; other kinds keep the neutral false.
                rd.parameterInterpolate = rd.maxValue == 0 || rd.sliderInterpolate;
            }
        }
        // GestureTrigger(..., value=g.gid, gid=g.gid, isLoop, mustFinish). addGesture copies
        // rd.gid into Gesture only when != -1; an unencoded plain GESTURE keeps Java default 0.
        for (var entry : parsed.entrySet()) {
            ResolvedData rd = entry.getValue();
            if (!"gestureHeader".equals(rd.kind) || !"GESTURE".equals(rd.animationType)) continue;
            rd.gid = rd.gid == -1 ? 0 : rd.gid;
            rd.value = rd.gid;
            rd.parameter = -1;
            rd.bitMask = false;
            rd.parameterInterpolate = false;
        }
        // SETUP/FINISH: named legacy names ($pre$/$post$ p:/c:/g:) are classified here, but
        // upstream finishLoading() folds them into a wrapper owned by the existing target trigger.
        // The neutral schema has no per-trigger staged anchors and ModernSession expects separate
        // kind="staged" members without their own ordinary animation, so no partial staged group
        // is synthesized: kind stays gestureHeader and staged stays empty.
        for (int id : parsed.keySet()) {
            ResolvedData rd = parsed.get(id);
            if (rd.components == null) throw new IOException("Legacy animation id " + id + " is missing ANIMATION_INFO");
            animations.add(animationJson(id, rd));
            triggers.add(triggerJson(id, rd));
        }
        var fields = new LinkedHashMap<String, JsonValue>();
        fields.put("animations", new JsonArray(animations));
        fields.put("triggers", new JsonArray(triggers));
        fields.put("staged", new JsonArray(new ArrayList<>()));
        fields.put("blank", new JsonNumber(blank));
        fields.put("reset", new JsonNumber(reset));
        fields.put("profile", new JsonString(profile == null ? "" : profile));
        fields.put("gestureButtons", new JsonArray(new ArrayList<>()));
        fields.put("parameters", new JsonArray(new ArrayList<>()));
        fields.put("parameterDefaults", new JsonArray(parameterDefaults(parameterDefaults)));
        fields.put("localParameterDefaults", new JsonArray(parameterDefaults(new int[ModernAnimation.PARAMETER_TABLE_SIZE])));
        return new JsonObject(fields);
    }

    /**
     * Iteration order of a default java.util.HashMap populated with these non-negative Integer
     * ids in encounter order: final capacity is the first power of two above 0.75 load, entries
     * are visited bucket by bucket and insertion order within each bucket.
     */
    private static List<Integer> legacyHashMapOrder(Set<Integer> ids) {
        int n = ids.size();
        int capacity = 16;
        while (n > (int) (capacity * 0.75f)) capacity <<= 1;
        if (n == 0) return List.of();
        var buckets = new ArrayList<List<Integer>>(capacity);
        for (int i = 0; i < capacity; i++) buckets.add(new ArrayList<>());
        for (int id : ids) buckets.get(id & (capacity - 1)).add(id);
        var ordered = new ArrayList<Integer>(n);
        for (var bucket : buckets) ordered.addAll(bucket);
        return ordered;
    }

    private static List<JsonValue> parameterDefaults(int[] table) {
        var values = new ArrayList<JsonValue>(ModernAnimation.PARAMETER_TABLE_SIZE);
        for (int i = 0; i < ModernAnimation.PARAMETER_TABLE_SIZE; i++) values.add(new JsonNumber(i < table.length ? table[i] & 255 : 0));
        return values;
    }

    private JsonObject animationJson(int triggerId, ResolvedData rd) throws IOException {
        var channels = new ArrayList<JsonValue>();
        int next = 0;
        for (int cid = 0; cid < rd.components.length; cid++) {
            token.check();
            int cube = rd.components[cid];
            for (int k = 0; k < 12; k++) {
                int channelId = next++;
                float[][] vector = switch (k / 3) {
                    case 0 -> rd.pos[cid];
                    case 1 -> rd.rot[cid];
                    case 2 -> rd.color[cid];
                    default -> rd.scale[cid];
                };
                // Channels without a legacy data block (or without frames) carry no curve and
                // are omitted; their slot ids stay those of the full 13-channel component layout.
                if (vector == null || rd.frames == 0) continue;
                var fields = new LinkedHashMap<String, JsonValue>();
                fields.put("id", new JsonNumber(channelId));
                fields.put("name", new JsonString(ModernAnimationCodec.CHANNELS.get(k)));
                fields.put("cube", new JsonNumber(cube));
                fields.put("interpolator", new JsonString(rd.interpolator));
                var frames = new ArrayList<JsonValue>(rd.frames);
                for (int f = 0; f < rd.frames; f++) {
                    token.check();
                    float value = vector[k % 3][f];
                    if (!Float.isFinite(value)) throw new IllegalArgumentException("Non-finite legacy animation frame");
                    frames.add(new JsonNumber(value));
                }
                fields.put("frames", new JsonArray(frames));
                channels.add(new JsonObject(fields));
            }
            int visibleId = next++;
            if (rd.show[cid] != null && rd.frames > 0) {
                var visibleFields = new LinkedHashMap<String, JsonValue>();
                visibleFields.put("id", new JsonNumber(visibleId));
                visibleFields.put("name", new JsonString("visible"));
                visibleFields.put("cube", new JsonNumber(cube));
                var frames = new ArrayList<JsonValue>(rd.frames);
                for (boolean value : rd.show[cid]) frames.add(new JsonBoolean(value));
                visibleFields.put("frames", new JsonArray(frames));
                channels.add(new JsonObject(visibleFields));
            }
        }
        var fields = new LinkedHashMap<String, JsonValue>();
        fields.put("trigger", new JsonNumber(triggerId));
        fields.put("priority", new JsonNumber(rd.priority));
        fields.put("duration", new JsonNumber(rd.duration));
        fields.put("additive", new JsonBoolean(rd.additive));
        fields.put("channels", new JsonArray(channels));
        return new JsonObject(fields);
    }

    private static JsonObject triggerJson(int id, ResolvedData rd) {
        var fields = new LinkedHashMap<String, JsonValue>();
        fields.put("id", new JsonNumber(id));
        fields.put("kind", new JsonString(rd.kind));
        if (rd.pose != null) fields.put("pose", new JsonString(rd.pose));
        if (rd.animationType != null) fields.put("animationType", new JsonString(rd.animationType));
        fields.put("parameter", new JsonNumber(rd.parameter));
        fields.put("value", new JsonNumber(rd.value));
        fields.put("gid", new JsonNumber(rd.gid));
        fields.put("looping", new JsonBoolean(rd.looping));
        fields.put("layerControl", new JsonBoolean(rd.layerControl));
        fields.put("bitMask", new JsonBoolean(rd.bitMask));
        fields.put("parameterInterpolate", new JsonBoolean(rd.parameterInterpolate));
        fields.put("mustFinish", new JsonBoolean(rd.mustFinish));
        return new JsonObject(fields);
    }
}
