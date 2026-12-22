package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.IOException;
import java.util.*;

/**
 * Normalises the Modern (tom5454 CPM) RENDER_EFFECT object blocks (block kind 8) into immutable
 * JSON instructions. Geometry application and rendering stay with the host; no game classes are
 * referenced here. Enum ordinals follow RenderEffects at the pinned upstream snapshot.
 */
final class ModernEffectsCodec {
    static final List<String> EFFECTS = List.of("GLOW", "SCALE", "HIDE", "COLOR", "SINGLE_TEX",
            "PER_FACE_UV", "UV_OVERFLOW", "ITEM", "HIDE_SKULL", "REMOVE_ARMOR_OFFSET", "EXTRUDE",
            "PLAYER_SCALE", "MODEL_SCALE", "SCALING", "COPY_TRANSFORM", "FIRST_PERSON_HAND",
            "DISABLE_VANILLA", "REMOVE_BED_OFFSET", "INVIS_GLOW");
    // Direction ordinal order used by PerFaceUV.readFaces.
    static final List<String> DIRECTIONS = List.of("up", "down", "north", "south", "east", "west");

    private final BoundedJson.Quota quota;
    private final CancellationToken token;
    private ModernEffectsCodec(BoundedJson.Quota quota, CancellationToken token) {
        this.quota = quota; this.token = token;
    }

    static JsonObject decode(List<ModernBlocks> blocks, BoundedJson.Quota quota, CancellationToken token) throws IOException {
        var codec = new ModernEffectsCodec(quota, token);
        var list = new ArrayList<JsonValue>();
        for (var block : blocks) {
            token.check();
            quota.charge(128);
            list.add(codec.effect(block));
        }
        return new JsonObject(Map.of("effects", new JsonArray(list)));
    }

    private JsonObject effect(ModernBlocks in) throws IOException {
        int ordinal = in.u8();
        var fields = new LinkedHashMap<String, JsonValue>();
        String name = ordinal < EFFECTS.size() ? EFFECTS.get(ordinal) : null;
        fields.put("type", new JsonString(name == null ? "UNKNOWN_" + ordinal : name));
        switch (name == null ? "" : name) {
            case "GLOW", "HIDE", "EXTRUDE", "DISABLE_VANILLA", "SINGLE_TEX" -> fields.put("id", new JsonNumber(in.integer()));
            case "COLOR" -> { fields.put("id", new JsonNumber(in.integer())); fields.put("rgb", new JsonNumber(rgb(in))); }
            case "UV_OVERFLOW" -> { fields.put("id", new JsonNumber(in.integer())); fields.put("u", new JsonNumber(in.integer()));
                fields.put("v", new JsonNumber(in.integer())); }
            case "SCALE" -> { fields.put("id", new JsonNumber(in.integer())); fields.put("mcScale", new JsonNumber(in.i16() / 682.0));
                fields.put("scale", vector(in, 682.0)); }
            case "PER_FACE_UV" -> {
                fields.put("id", new JsonNumber(in.integer()));
                int mask = in.u8();
                var faces = new LinkedHashMap<String, JsonValue>();
                for (int direction = 0; direction < DIRECTIONS.size(); direction++) {
                    if ((mask & (1 << direction)) == 0) continue;
                    int sx = in.integer(), sy = in.integer(), ex = in.integer(), ey = in.integer(), rot = in.u8();
                    faces.put(DIRECTIONS.get(direction), new JsonObject(Map.of("sx", new JsonNumber(sx), "sy", new JsonNumber(sy),
                            "ex", new JsonNumber(ex), "ey", new JsonNumber(ey), "rotation", new JsonNumber(rot))));
                }
                fields.put("faces", new JsonObject(faces));
            }
            case "ITEM" -> { fields.put("id", new JsonNumber(in.integer())); fields.put("slot", new JsonNumber(in.u8()));
                fields.put("slotId", new JsonNumber((byte) in.u8())); }
            case "HIDE_SKULL", "REMOVE_ARMOR_OFFSET" -> fields.put("flag", new JsonBoolean(in.u8() != 0));
            case "PLAYER_SCALE" -> { fields.put("eyeHeight", new JsonNumber(in.i16() / 100.0));
                fields.put("hitboxWidth", new JsonNumber(in.i16() / 100.0)); fields.put("hitboxHeight", new JsonNumber(in.i16() / 100.0)); }
            case "MODEL_SCALE" -> { fields.put("pos", vector(in, 682.0)); fields.put("rotation", angles(in));
                fields.put("scale", vector(in, 682.0)); }
            case "SCALING" -> {
                var scaling = new ArrayList<JsonValue>();
                while (in.remaining() > 0) {
                    token.check();
                    int option = in.u8(); double value = in.i16() / 682.0;
                    scaling.add(new JsonObject(Map.of("option", new JsonNumber(option), "value", new JsonNumber(value))));
                }
                fields.put("options", new JsonArray(scaling));
            }
            case "COPY_TRANSFORM" -> { fields.put("from", new JsonNumber(in.integer())); fields.put("to", new JsonNumber(in.integer()));
                int copy = in.integer(); fields.put("copy", new JsonNumber(copy));
                if ((copy & (1 << 14)) != 0) fields.put("multiply", new JsonNumber(Float.intBitsToFloat(readInt(in))));
                else fields.put("multiply", new JsonNumber(1.0)); }
            case "FIRST_PERSON_HAND" -> {
                var hands = new LinkedHashMap<String, JsonValue>();
                for (String side : List.of("left", "right")) {
                    hands.put(side, new JsonObject(Map.of("pos", vector(in, 682.0), "rotation", angles(in), "scale", vector(in, 682.0))));
                }
                fields.put("hands", new JsonObject(hands));
            }
            case "REMOVE_BED_OFFSET", "INVIS_GLOW" -> { }
            default -> {
                if (in.remaining() != 0) throw new IOException("Unknown Modern render effect " + ordinal);
            }
        }
        in.end();
        return new JsonObject(fields);
    }

    private static double rgb(ModernBlocks in) throws IOException {
        int r = in.u8(), g = in.u8(), b = in.u8();
        return (r << 16) | (g << 8) | b;
    }
    private static JsonArray vector(ModernBlocks in, double divisor) throws IOException {
        return vector(in, in.i16() / divisor, in.i16() / divisor, in.i16() / divisor);
    }
    private static JsonArray angles(ModernBlocks in) throws IOException {
        double u = 2 * Math.PI / 65535.0;
        return vector(in, in.i16() * u, in.i16() * u, in.i16() * u);
    }
    private static JsonArray vector(ModernBlocks in, double x, double y, double z) throws IOException {
        return new JsonArray(List.of(new JsonNumber(x), new JsonNumber(y), new JsonNumber(z)));
    }
    private static int readInt(ModernBlocks in) throws IOException {
        int a = in.u8(), b = in.u8(), c = in.u8(), d = in.u8();
        return a | (b << 8) | (c << 16) | (d << 24);
    }
}
