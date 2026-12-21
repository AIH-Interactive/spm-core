package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.IOException;
import java.util.*;

/** Scratch representation for already normalised, axis-aligned box geometry. */
final class StaticBoxes {
    private final List<JsonValue> bones = new ArrayList<>();
    private final BoundedJson.Quota quota;

    StaticBoxes(BoundedJson.Quota quota) { this.quota = quota; }

    static JsonArray vector(double... values) {
        List<JsonValue> numbers = new ArrayList<>(values.length);
        for (double value : values) numbers.add(new JsonNumber(value));
        return new JsonArray(numbers);
    }

    static double number(JsonValue value) throws IOException {
        if (value instanceof JsonNumber n) return n.value();
        throw new IOException("Expected numeric component");
    }

    static double[] vector(JsonValue value, int size) throws IOException {
        if (!(value instanceof JsonArray a) || a.values().size()!=size)
            throw new IOException("Expected vector of length " + size);
        double[] out = new double[size];
        for (int i=0;i<size;i++) out[i] = number(a.values().get(i));
        return out;
    }

    static JsonObject object(JsonValue value) throws IOException {
        if (value instanceof JsonObject obj) return obj;
        throw new IOException("Expected object");
    }

    static List<JsonValue> list(JsonObject obj, String key) throws IOException {
        if (!obj.containsKey(key)) return List.of();
        if (obj.get(key) instanceof JsonArray array) return array.values();
        throw new IOException("Expected array: " + key);
    }

    static boolean flag(JsonObject obj, String key, boolean fallback) throws IOException {
        if (!obj.containsKey(key)) return fallback;
        if (obj.get(key) instanceof JsonBoolean b) return b.value();
        throw new IOException("Expected boolean: " + key);
    }

    JsonObject box(JsonArray origin, double[] size, JsonArray uv, double inflate, boolean mirror) throws IOException {
        quota.charge(2048);
        for (double axis : size) if (axis<0) throw new IOException("Negative box size");
        return new JsonObject(Map.of("origin",origin,"size",vector(size),"uv",uv,
                "inflate",new JsonNumber(inflate),"mirror",new JsonBoolean(mirror)));
    }

    void bone(String name, String parent, JsonArray pivot, JsonArray angles,
              boolean hidden, List<JsonValue> cubes) throws IOException {
        quota.charge(1536);
        var data = new LinkedHashMap<String,JsonValue>();
        data.put("name",new JsonString(name));
        if (parent!=null) data.put("parent",new JsonString(parent));
        data.put("pivot",pivot);
        data.put("rotation",angles);
        data.put("cubes_hidden",new JsonBoolean(hidden));
        data.put("cubes",new JsonArray(cubes));
        bones.add(new JsonObject(data));
    }

    void legacySurfaces() throws IOException {
        for(int i=0;i<bones.size();i++)
            bones.set(i,CpmSurfaces.convert(object(bones.get(i)),false,quota));
    }

    void append(CpmGeometry target, double width, double height, ResourceKey texture) throws IOException {
        if (bones.isEmpty()) throw new IOException("Empty CPM skeleton");
        if (width<1 || height<1 || width!=Math.rint(width) || height!=Math.rint(height))
            throw new IOException("Invalid texture dimensions");
        var description = new JsonObject(Map.of("identifier",new JsonString("geometry.cpm"),
                "texture_width",new JsonNumber(width),"texture_height",new JsonNumber(height)));
        target.addGeometry(new JsonObject(Map.of("description",description,"bones",new JsonArray(bones))),
                "1.12.0",texture);
    }
}
