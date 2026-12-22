package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.EOFException;
import java.io.IOException;
import java.util.*;

/**
 * Reads the Modern (tom5454 CPM) ANIMATION_NEW object stream into immutable JSON data.
 * Every block is bounded by its declared length; no interpolation or pose evaluation happens here.
 */
final class ModernAnimationCodec {
    private static final int END = 0, NEW_ANIM = 1, NEW_TRIGGER = 2, INIT_BUILTIN_TRIGGER = 3,
            INIT_NAMED_TRIGGER = 4, INIT_PARAMETER_TRIGGER = 5, INIT_STAGED_TRIGGER = 6,
            CONSTANT_FRAME_TIME_FLOAT = 7, CONSTANT_FRAME_TIME_BOOLEAN = 8, CUBES_TO_CHANNELS = 9,
            CONTROL_INFO = 10, GESTURE_BUTTON = 11, PARAMETERS = 12, INIT_STAGED_ANIM = 13;
    private static final int MAX_BLOCK = 16 << 20;
    // Enum ordinal order at tom5454/CustomPlayerModels@8cdeda4.
    static final List<String> ANIMATION_TYPES = List.of("POSE", "CUSTOM_POSE", "GESTURE", "LAYER", "VALUE_LAYER", "SETUP", "FINISH");
    static final List<String> INTERPOLATORS = List.of("POLY_LOOP", "POLY_SINGLE", "LINEAR_LOOP", "LINEAR_SINGLE", "NO_INTERPOLATE", "TRIG_LOOP", "TRIG_SINGLE");
    static final List<String> STAGES = List.of("SETUP", "PLAY", "FINISH");
    static final List<String> CHANNELS = List.of("posX", "posY", "posZ", "rotX", "rotY", "rotZ",
            "colorR", "colorG", "colorB", "scaleX", "scaleY", "scaleZ", "visible");
    // Order of VanillaPose.values() at the pinned commit; 72 entries.
    static final List<String> VANILLA_POSES = List.of("CUSTOM", "STANDING", "WALKING", "RUNNING", "SNEAKING", "SWIMMING",
            "FALLING", "SLEEPING", "RIDING", "FLYING", "DYING", "SKULL_RENDER", "GLOBAL", "CREATIVE_FLYING", "EATING_LEFT",
            "EATING_RIGHT", "RETRO_SWIMMING", "JUMPING", "SNEAK_WALK", "PUNCH_LEFT", "PUNCH_RIGHT", "ARMOR_HEAD", "ARMOR_BODY",
            "ARMOR_LEGS", "ARMOR_BOOTS", "WEARING_ELYTRA", "BOW_LEFT", "BOW_RIGHT", "CROSSBOW_LEFT", "CROSSBOW_RIGHT",
            "CROSSBOW_CH_LEFT", "CROSSBOW_CH_RIGHT", "TRIDENT_LEFT", "TRIDENT_RIGHT", "TRIDENT_SPIN", "SPYGLASS_LEFT",
            "SPYGLASS_RIGHT", "HOLDING_LEFT", "HOLDING_RIGHT", "WEARING_SKULL", "BLOCKING_LEFT", "BLOCKING_RIGHT",
            "PARROT_LEFT", "PARROT_RIGHT", "HURT", "ON_FIRE", "FREEZING", "ON_LADDER", "CLIMBING_ON_LADDER", "SPEAKING",
            "TOOT_HORN_LEFT", "TOOT_HORN_RIGHT", "IN_GUI", "FIRST_PERSON_MOD", "VOICE_MUTED", "VR_FIRST_PERSON",
            "VR_THIRD_PERSON_SITTING", "VR_THIRD_PERSON_STANDING", "FIRST_PERSON_HAND", "HEALTH", "HUNGER", "AIR",
            "IN_MENU", "INVISIBLE", "LIGHT", "HEAD_ROTATION_YAW", "HEAD_ROTATION_PITCH", "BRUSH_LEFT", "BRUSH_RIGHT",
            "CRAWLING", "SPEAR_LEFT", "SPEAR_RIGHT");

    private final BoundedJson.Quota quota;
    private final CancellationToken token;

    ModernAnimationCodec(BoundedJson.Quota quota, CancellationToken token) { this.quota = quota; this.token = token; }

    private static final class Animation {
        int trigger, priority, duration;
        boolean additive;
        final Map<Integer, Channel> channels = new TreeMap<>();
    }
    private static final class Channel {
        String name; int cube;
        String interpolation;
        float[] floats; boolean[] bools;
    }
    private static final class Trigger {
        int id; String kind; String pose; String animationType; int stageId = -1; String stage;
        boolean looping, layerControl, bitMask, parameterInterpolate, mustFinish;
        int parameter = -1, value, gid = -1;
    }

    JsonObject decode(byte[] bytes) throws IOException {
        return read(new ModernBlocks(bytes));
    }

    private JsonObject read(ModernBlocks in) throws IOException {
        var animations = new ArrayList<Animation>();
        var triggers = new ArrayList<Trigger>();
        var staged = new ArrayList<Integer>();
        Animation current = null;
        Trigger currentTrigger = null;
        int blank = 0, reset = 0;
        String profile = "";
        var gestureButtons = new ArrayList<JsonValue>();
        var parameters = new ArrayList<JsonValue>();
        // ParameterDetails.DEFAULT: two zero sync bytes and no local bytes, zero-padded to 256.
        int[] parameterDefaults = new int[ModernAnimation.PARAMETER_TABLE_SIZE];
        int[] localParameterDefaults = new int[ModernAnimation.PARAMETER_TABLE_SIZE];
        int guard = 0;
        while (in.remaining() > 0) {
            token.check();
            if (++guard > quota.policy.maxEntries()) throw new IOException("Too many Modern animation tags");
            quota.charge(256);
            int tag = in.u8();
            ModernBlocks block = in.block(MAX_BLOCK);
            if (tag == END) { block.end(); break; }
            switch (tag) {
                case NEW_ANIM -> {
                    var a = new Animation();
                    a.trigger = unsigned(block); a.priority = signed(block); a.duration = unsigned(block);
                    animations.add(a); current = a;
                }
                case NEW_TRIGGER -> { currentTrigger = new Trigger(); currentTrigger.id = triggers.size(); triggers.add(currentTrigger); }
                case INIT_BUILTIN_TRIGGER -> {
                    require(currentTrigger, "builtin trigger");
                    int pose = block.u8();
                    if (pose >= VANILLA_POSES.size()) throw new IOException("Unknown VanillaPose ordinal " + pose);
                    currentTrigger.kind = "builtin"; currentTrigger.pose = VANILLA_POSES.get(pose); currentTrigger.animationType = "POSE";
                    currentTrigger.looping = true; currentTrigger.mustFinish = (block.u8() & 16) != 0;
                }
                case INIT_NAMED_TRIGGER -> {
                    require(currentTrigger, "named trigger");
                    currentTrigger.kind = "named"; currentTrigger.animationType = animationType(block.u8());
                    currentTrigger.parameter = currentTrigger.animationType.equals("GESTURE") ? 1 : 0;
                    int flags = block.u8();
                    currentTrigger.layerControl = (flags & 1) != 0; currentTrigger.looping = (flags & 2) != 0;
                    currentTrigger.bitMask = (flags & 4) != 0; currentTrigger.mustFinish = (flags & 16) != 0;
                    currentTrigger.value = block.u8();
                    if (currentTrigger.layerControl) {
                        int gid = block.u8();
                        currentTrigger.gid = gid == 255 ? -1 : gid;
                    }
                }
                case INIT_PARAMETER_TRIGGER -> {
                    require(currentTrigger, "parameter trigger");
                    currentTrigger.kind = "parameter"; currentTrigger.animationType = animationType(block.u8());
                    int flags = block.u8();
                    currentTrigger.looping = (flags & 2) != 0; currentTrigger.bitMask = (flags & 4) != 0;
                    currentTrigger.parameterInterpolate = (flags & 8) != 0; currentTrigger.mustFinish = (flags & 16) != 0;
                    currentTrigger.parameter = unsigned(block); currentTrigger.value = block.u8();
                }
                case INIT_STAGED_TRIGGER -> {
                    require(currentTrigger, "staged trigger");
                    currentTrigger.kind = "staged"; currentTrigger.animationType = "SETUP";
                    int stage = block.u8();
                    if (stage >= STAGES.size()) throw new IOException("Unknown stage ordinal " + stage);
                    currentTrigger.stage = STAGES.get(stage); currentTrigger.stageId = unsigned(block);
                    currentTrigger.mustFinish = (block.u8() & 16) != 0;
                }
                case CONSTANT_FRAME_TIME_FLOAT -> {
                    require(current, "float frames");
                    String interp = interpolator(block.u8());
                    int frames = unsigned(block), count = unsigned(block);
                    if (frames > Short.MAX_VALUE || count > Short.MAX_VALUE) throw new IOException("Modern animation frame table too large");
                    quota.charge(64L * Math.max(1, frames) * Math.max(1, count));
                    for (int i = 0; i < count; i++) {
                        token.check();
                        int id = unsigned(block);
                        Channel c = current.channels.computeIfAbsent(id, ModernAnimationCodec::newChannel);
                        float[] values = new float[frames];
                        for (int f = 0; f < frames; f++) values[f] = (float)(signed(block) / 682.0);
                        c.interpolation = interp; c.floats = values; c.bools = null;
                    }
                    block.end();
                }
                case CONSTANT_FRAME_TIME_BOOLEAN -> {
                    require(current, "boolean frames");
                    int frames = unsigned(block), count = unsigned(block);
                    if (frames > Short.MAX_VALUE || count > Short.MAX_VALUE) throw new IOException("Modern animation frame table too large");
                    quota.charge(16L * (frames + 7) / 8 * Math.max(1, count));
                    for (int i = 0; i < count; i++) {
                        token.check();
                        int id = unsigned(block);
                        Channel c = current.channels.computeIfAbsent(id, ModernAnimationCodec::newChannel);
                        boolean[] values = new boolean[frames];
                        for (int f = 0; f < frames; f += 8) {
                            int bits = block.u8();
                            for (int j = 0; j < 8 && f + j < frames; j++) values[f + j] = (bits & (1 << j)) != 0;
                        }
                        c.bools = values; c.floats = null;
                    }
                    block.end();
                }
                case CUBES_TO_CHANNELS -> {
                    require(current, "cube channels");
                    int cubeCount = unsigned(block), componentCount = unsigned(block);
                    current.additive = (block.u8() & 1) != 0;
                    if (componentCount != 12 && componentCount != 0) throw new IOException("Unexpected Modern channel count " + componentCount);
                    if (cubeCount > quota.policy.maxCollectionEntries()) throw new IOException("Modern animation cube count");
                    int next = current.channels.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1;
                    quota.charge(48L * cubeCount * (componentCount == 12 ? 13 : 1));
                    for (int i = 0; i < cubeCount; i++) {
                        token.check();
                        int cube = unsigned(block);
                        if (componentCount == 12) {
                            for (String name : CHANNELS.subList(0, 12)) {
                                Channel c = new Channel(); c.name = name; c.cube = cube; current.channels.put(next++, c);
                            }
                        }
                        Channel v = new Channel(); v.name = "visible"; v.cube = cube; current.channels.put(next++, v);
                    }
                    block.end();
                }
                case CONTROL_INFO -> {
                    blank = block.u8(); reset = block.u8(); profile = block.text(); block.end();
                }
                case INIT_STAGED_ANIM -> { staged.add(unsigned(block)); block.end(); }
                case PARAMETERS -> {
                    // ParameterDetails.parse: readByteArray(256) twice. IOHelper's byte arrays are
                    // VarInt-length-prefixed; 256 is the maximum, not a fixed read size.
                    int opaqueBytes = block.remaining();
                    parameterDefaults = parameterDefaults(block, "sync");
                    if (block.remaining() == 0)
                        throw new IOException("Modern PARAMETERS: truncated block, missing local defaults");
                    localParameterDefaults = parameterDefaults(block, "local");
                    if (block.remaining() != 0)
                        throw new IOException("Modern PARAMETERS: " + block.remaining()
                                + " trailing bytes after local defaults");
                    parameters.add(new JsonNumber(opaqueBytes));
                    quota.charge(4L * 2 * ModernAnimation.PARAMETER_TABLE_SIZE);
                }
                default -> {
                    // Menu/button blobs are retained as opaque counts for the host UI layer.
                    if (tag == GESTURE_BUTTON) gestureButtons.add(new JsonNumber(block.remaining()));
                    // Unknown tags are skipped safely because each object block is length-delimited.
                }
            }
        }
        return toJson(animations, triggers, staged, blank, reset, profile, gestureButtons, parameters,
                parameterDefaults, localParameterDefaults);
    }

    /**
     * Reads one unsigned-byte default table: an IOHelper byte array (VarInt length, then that
     * many raw bytes), bounded to 256 entries as in ParameterDetails.readByteArray(256).
     * Shorter arrays are zero-padded. Length overflow and truncation are explicit IOExceptions.
     */
    private static int[] parameterDefaults(ModernBlocks block, String which) throws IOException {
        String label = "Modern PARAMETERS " + which + " defaults";
        int length;
        try {
            length = unsigned(block);
        } catch (IOException malformed) {
            throw new IOException(label + ": invalid or truncated length prefix", malformed);
        }
        if (length > ModernAnimation.PARAMETER_TABLE_SIZE) {
            throw new IOException(label + ": array length " + length
                    + " exceeds maximum " + ModernAnimation.PARAMETER_TABLE_SIZE);
        }
        if (length > block.remaining()) {
            throw new IOException(label + ": truncated array, declared " + length
                    + " bytes but only " + block.remaining() + " remain");
        }
        int[] table = new int[ModernAnimation.PARAMETER_TABLE_SIZE];
        for (int i = 0; i < length; i++) {
            try {
                table[i] = block.u8();
            } catch (EOFException truncated) {
                throw new IOException(label + ": truncated array at byte " + i + " of " + length, truncated);
            }
        }
        return table;
    }

    private static Channel newChannel(int id) {
        Channel c = new Channel(); c.name = id >= 0 && id < CHANNELS.size() ? CHANNELS.get(id) : "ch" + id; return c;
    }
    private static void require(Object value, String what) throws IOException {
        if (value == null) throw new IOException("Missing state for Modern animation " + what);
    }
    private static int unsigned(ModernBlocks in) throws IOException {
        int n = in.integer(); if (n < 0) throw new IOException("Negative unsigned value"); return n;
    }
    /** CPM signed varint: first byte carries six payload bits plus sign bit 0x40. */
    private static int signed(ModernBlocks in) throws IOException {
        int b = in.u8(); boolean negative = (b & 0x40) != 0; int bits = 6;
        long value = b & 0x3f;
        while ((b & 0x80) != 0) {
            if (bits > 28) throw new IOException("Modern signed integer too large");
            b = in.u8(); value |= (long)(b & 0x7f) << bits; bits += 7;
        }
        if (value > Integer.MAX_VALUE) throw new IOException("Modern signed integer overflow");
        return negative ? -(int)value : (int)value;
    }
    private static String animationType(int ordinal) throws IOException {
        if (ordinal >= ANIMATION_TYPES.size()) throw new IOException("Unknown Modern animation type " + ordinal);
        return ANIMATION_TYPES.get(ordinal);
    }
    private static String interpolator(int ordinal) throws IOException {
        if (ordinal >= INTERPOLATORS.size()) throw new IOException("Unknown Modern interpolator " + ordinal);
        return INTERPOLATORS.get(ordinal);
    }

    private JsonObject toJson(List<Animation> animations, List<Trigger> triggers, List<Integer> staged,
                              int blank, int reset, String profile, List<JsonValue> buttons, List<JsonValue> parameters,
                              int[] parameterDefaults, int[] localParameterDefaults) {
        var anims = new ArrayList<JsonValue>();
        for (Animation a : animations) {
            var channels = new ArrayList<JsonValue>();
            for (var e : a.channels.entrySet()) {
                Channel c = e.getValue();
                var fields = new LinkedHashMap<String, JsonValue>();
                fields.put("id", new JsonNumber(e.getKey())); fields.put("name", new JsonString(c.name));
                fields.put("cube", new JsonNumber(c.cube));
                if (c.interpolation != null) fields.put("interpolator", new JsonString(c.interpolation));
                var frames = new ArrayList<JsonValue>();
                if (c.floats != null) for (float v : c.floats) {
                    if (!Float.isFinite(v)) throw new IllegalArgumentException("Non-finite Modern animation frame");
                    frames.add(new JsonNumber(v));
                }
                if (c.bools != null) for (boolean v : c.bools) frames.add(new JsonBoolean(v));
                if (!frames.isEmpty()) fields.put("frames", new JsonArray(frames));
                channels.add(new JsonObject(fields));
            }
            var fields = new LinkedHashMap<String, JsonValue>();
            fields.put("trigger", new JsonNumber(a.trigger)); fields.put("priority", new JsonNumber(a.priority));
            fields.put("duration", new JsonNumber(a.duration)); fields.put("additive", new JsonBoolean(a.additive));
            fields.put("channels", new JsonArray(channels));
            anims.add(new JsonObject(fields));
        }
        var trs = new ArrayList<JsonValue>();
        for (Trigger t : triggers) {
            var fields = new LinkedHashMap<String, JsonValue>();
            fields.put("id", new JsonNumber(t.id)); fields.put("kind", new JsonString(t.kind == null ? "empty" : t.kind));
            if (t.pose != null) fields.put("pose", new JsonString(t.pose));
            if (t.animationType != null) fields.put("animationType", new JsonString(t.animationType));
            if (t.stage != null) fields.put("stage", new JsonString(t.stage));
            if (t.stageId >= 0) fields.put("stageId", new JsonNumber(t.stageId));
            fields.put("parameter", new JsonNumber(t.parameter)); fields.put("value", new JsonNumber(t.value));
            fields.put("gid", new JsonNumber(t.gid)); fields.put("looping", new JsonBoolean(t.looping));
            fields.put("layerControl", new JsonBoolean(t.layerControl)); fields.put("bitMask", new JsonBoolean(t.bitMask));
            fields.put("parameterInterpolate", new JsonBoolean(t.parameterInterpolate)); fields.put("mustFinish", new JsonBoolean(t.mustFinish));
            trs.add(new JsonObject(fields));
        }
        var stagedJson = new ArrayList<JsonValue>(); for (int id : staged) stagedJson.add(new JsonNumber(id));
        var fields = new LinkedHashMap<String, JsonValue>();
        fields.put("animations", new JsonArray(anims)); fields.put("triggers", new JsonArray(trs));
        fields.put("staged", new JsonArray(stagedJson));
        fields.put("blank", new JsonNumber(blank)); fields.put("reset", new JsonNumber(reset));
        fields.put("profile", new JsonString(profile == null ? "" : profile));
        fields.put("gestureButtons", new JsonArray(buttons)); fields.put("parameters", new JsonArray(parameters));
        fields.put("parameterDefaults", new JsonArray(parameterDefaults(parameterDefaults)));
        fields.put("localParameterDefaults", new JsonArray(parameterDefaults(localParameterDefaults)));
        return new JsonObject(fields);
    }

    private static List<JsonValue> parameterDefaults(int[] table) {
        var values = new ArrayList<JsonValue>(ModernAnimation.PARAMETER_TABLE_SIZE);
        for (int i = 0; i < ModernAnimation.PARAMETER_TABLE_SIZE; i++)
            values.add(new JsonNumber(i < table.length ? table[i] & 255 : 0));
        return values;
    }

}
