package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.io.IOException;
import java.util.*;

/**
 * Decodes Modern (tom5454 CPM) ROOT_INFO blocks (block kind 22) into neutral JSON. Upstream lists
 * one declaration per vanilla/root-model attachment; names follow RootModelType and
 * PlayerModelParts ordinal order at the pinned 8cdeda4 snapshot. The block only encodes metadata:
 * binding these roots onto a host's vanilla ModelRenderers happens in the host adapter.
 */
final class ModernRootInfoCodec {
    static final List<String> ROOT_MODELS = List.of("CAPE", "ELYTRA_LEFT", "ELYTRA_RIGHT", "ARMOR_HELMET",
            "ARMOR_BODY", "ARMOR_LEFT_ARM", "ARMOR_RIGHT_ARM", "ARMOR_LEGGINGS_BODY", "ARMOR_LEFT_LEG",
            "ARMOR_RIGHT_LEG", "ARMOR_LEFT_FOOT", "ARMOR_RIGHT_FOOT");
    static final List<String> PLAYER_PARTS = List.of("HEAD", "BODY", "LEFT_ARM", "RIGHT_ARM", "LEFT_LEG",
            "RIGHT_LEG", "CUSTOM_PART");
    private static final int ROOT_HIDDEN = 1 << 0, ROOT_CREATE = 1 << 1, ROOT_MODEL = 1 << 2,
            ROOT_TRANSFORM = 1 << 3, ROOT_DISABLE_VANILLA = 1 << 4;

    private ModernRootInfoCodec() {}

    static JsonObject decode(byte[] bytes) throws IOException {
        var in = new ModernBlocks(bytes);
        int flags = in.u8();
        boolean modelRoot = (flags & ROOT_MODEL) != 0;
        int ordinal = in.u8();
        var list = modelRoot ? ROOT_MODELS : PLAYER_PARTS;
        if (ordinal >= list.size()) throw new IOException("Unknown Modern root ordinal " + ordinal);
        var fields = new LinkedHashMap<String, JsonValue>();
        fields.put("root", new JsonString(list.get(ordinal)));
        fields.put("rootClass", new JsonString(modelRoot ? "ROOT_MODEL" : "PLAYER"));
        fields.put("hidden", new JsonBoolean((flags & ROOT_HIDDEN) != 0));
        fields.put("disableVanilla", new JsonBoolean((flags & ROOT_DISABLE_VANILLA) != 0));
        if ((flags & ROOT_TRANSFORM) != 0) {
            double[] pos = in.xyz();
            double[] rotation = new double[3];
            double unit = 2 * Math.PI / 65535.0;
            for (int i = 0; i < 3; i++) rotation[i] = in.i16() * unit;
            fields.put("pos", vector(pos));
            fields.put("rotation", vector(rotation));
        } else {
            fields.put("pos", vector(new double[]{0, 0, 0}));
            fields.put("rotation", vector(new double[]{0, 0, 0}));
        }
        if ((flags & ROOT_CREATE) != 0) {
            int createFrom = in.integer();
            if (createFrom < 0) throw new IOException("Negative Modern root source cube");
            fields.put("createFrom", new JsonNumber(createFrom));
        }
        in.end();
        return new JsonObject(fields);
    }

    private static JsonArray vector(double[] values) {
        var items = new ArrayList<JsonValue>(values.length);
        for (double v : values) {
            if (!Double.isFinite(v)) throw new IllegalArgumentException("Non-finite root transform");
            items.add(new JsonNumber(v));
        }
        return new JsonArray(items);
    }
}
