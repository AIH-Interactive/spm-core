package dev.spm.core.format.common;

import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.DocumentProbe;
import dev.spm.core.api.ImportRequest;
import dev.spm.core.api.ModelDocument.JsonObject;
import java.io.IOException;

/**
 * One lazily parsed view of a candidate document, shared by every content probe of an import.
 *
 * <p>Automatic format selection asks several adapters "is this yours?". Parsing the document once
 * and sharing the result keeps that selection at the cost of today's single probe instead of costing
 * one parse per registered format, and it means a 40 MiB project is not charged five times against
 * the caller's budget before the real import begins.
 *
 * <p>The parse is charged to the request exactly as an importer's own parse would be, and the charge
 * is released when this view closes. Malformed input is not an error here: the probes simply see no
 * keys, and the adapter that was actually selected reports the real failure.
 */
public final class JsonKeys implements DocumentProbe, AutoCloseable {
    private final ImportRequest request;
    private final byte[] bytes;
    private BoundedJson.Quota quota;
    private JsonObject root;
    private boolean parsed;
    private boolean closed;

    private JsonKeys(ImportRequest request, byte[] bytes) {
        this.request = request;
        this.bytes = bytes;
    }

    /** A view over one encoded entry; nothing is parsed until a probe asks. */
    public static JsonKeys of(ImportRequest request, byte[] bytes) {
        return new JsonKeys(request, bytes);
    }

    @Override public synchronized boolean hasKey(String key) {
        if (key == null) return false;
        JsonObject document = document();
        return document != null && document.get(key) != null;
    }

    /** The parsed root, or {@code null} when the entry is not a JSON object. */
    public synchronized JsonObject document() {
        if (closed) throw new IllegalStateException("Probe closed");
        if (!parsed) {
            parsed = true;
            try {
                quota = new BoundedJson.Quota(request.policy(), request.budget(), request.cancellation());
                root = BoundedJson.read(bytes, quota);
            } catch (IOException | RuntimeException unreadable) {
                root = null;
                if (quota != null) { quota.close(); quota = null; }
            }
        }
        return root;
    }

    /** True when the entry parsed as a JSON object; a probe answer of "no keys" is then meaningful. */
    public synchronized boolean isJsonObject() {
        return document() != null;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        root = null;
        if (quota != null) { quota.close(); quota = null; }
    }

    /** A probe for input that was not read as a document at all. */
    public static DocumentProbe empty() {
        return DocumentProbe.EMPTY;
    }

    /** Convenience for a probe over a policy-only request, used by tests and adapters' own checks. */
    public static boolean has(byte[] bytes, ImportRequest request, String key) {
        try (var probe = of(request, bytes)) {
            return probe.hasKey(key);
        }
    }

    /** Exposes the policy a caller used to bound a probe, for diagnostics. */
    public DecodePolicy policy() { return request.policy(); }

    /**
     * True when the first non-whitespace byte of the prefix opens a JSON object.
     *
     * <p>This is the cheap half of a JSON format probe: it rejects a ZIP, a binary payload or an
     * array from 64 bytes without parsing anything, and the exact key check then runs once against
     * the shared {@link JsonKeys} view.
     */
    public static boolean startsWithObject(java.nio.ByteBuffer prefix) {
        if (prefix == null) return false;
        for (int index = prefix.position(); index < prefix.limit(); index++) {
            int value = prefix.get(index) & 0xFF;
            if (value == ' ' || value == '\t' || value == '\r' || value == '\n') continue;
            return value == '{';
        }
        return false;
    }
}
