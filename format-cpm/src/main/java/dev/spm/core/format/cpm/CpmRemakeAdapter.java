package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;

/** Static Gamepiaynmo package import. Script execution and game effects are never part of decoding. */
public final class CpmRemakeAdapter extends StaticCpmAdapter {
    @Override public String formatId() { return "cpm-remake"; }
    @Override public boolean supports(FormatHint hint) { return hint == FormatHint.AUTO; }

    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        return supports(hint) && isModel(entry) && JsonKeys.startsWithObject(prefix);
    }

    private static boolean isModel(ResourceKey entry) {
        return entry.path().equals("model.json") || entry.path().endsWith("/model.json");
    }

    @Override public boolean acceptsDocument(ImportRequest request, byte[] bytes, DocumentProbe probe) {
        if (!isModel(request.source().entry()) || !probe.hasKey("parts")) return false;
        if (probe.hasKey("skeleton")) return true;
        if (!(probe instanceof JsonKeys keys)) return false;
        return keys.document().get("parts") instanceof JsonArray parts && !parts.values().isEmpty()
                && parts.values().get(0) instanceof JsonObject first && first.get("name") instanceof JsonString name
                && name.value().endsWith(".json");
    }

    @Override String previewWarning() {
        return "Static CPM preview only. Skeleton attachments, double-sided state, scripts and effects are not evaluated.";
    }

    @Override ModelDocument decode(ImportRequest request, CpmPackage pack, BoundedJson.Quota quota,
                                   ImportTransaction tx) throws IOException {
        var entry = request.source().entry();
        var root = pack.read(entry);
        if (root.containsKey("bones")) throw new IOException("Mixed Legacy and Remake definitions");
        if (!(root.get("parts") instanceof JsonArray parts) || parts.values().isEmpty())
            throw new IOException("Missing CPM parts");
        if (root.containsKey("skeleton") && !(root.get("skeleton") instanceof JsonObject))
            throw new IOException("Expected skeleton object");
        var geometry = new CpmGeometry(quota);
        var seen = new HashSet<ResourceKey>();
        for (var raw : parts.values()) {
            request.cancellation().check();
            if (!(raw instanceof JsonObject part) || !(part.get("name") instanceof JsonString name))
                throw new IOException("Missing CPM part name");
            var key = pack.sibling(name.value());
            if (!key.path().endsWith(".json") || key.equals(entry) || !seen.add(key))
                throw new IOException("Invalid or duplicate CPM part");
            if (part.containsKey("double_face") && !(part.get("double_face") instanceof JsonBoolean))
                throw new IOException("Invalid double_face");
            ResourceKey texture = null;
            if (part.containsKey("texture")) {
                if (!(part.get("texture") instanceof JsonString value)) throw new IOException("Invalid texture");
                if (value.value().contains(":"))
                    throw CpmPackage.failure(key,ImportErrorCode.UNSUPPORTED_FEATURE,"External texture",null);
                texture = pack.sibling(value.value());
            }
            geometry.addFile(pack.read(key),texture);
        }
        return geometry.finish(request.source().identity(),formatId(),root);
    }
}
