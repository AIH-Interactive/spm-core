package dev.spm.core.api;

import java.nio.ByteBuffer;

/** Extension SPI for future model formats; implementations share the request's budget and token. */
public interface ModelFormatAdapter extends ModelImporter {
    /** Unique stable format identifier, independent of a filename extension or Host identity. */
    String formatId();
    /** Read-only prefix of at most 64 bytes. This probe must not open resources or allocate a model. */
    boolean accepts(FormatHint hint,ResourceKey entry,ByteBuffer prefix);
    /**
     * Content probe used when the caller did not name a format.
     *
     * <p>The default asks {@link #accepts}, which sees only the first 64 bytes: enough for a magic
     * number, not enough for a JSON document whose shape is what identifies it. An adapter whose
     * format is recognised by a top-level key overrides this and answers from the shared
     * {@link DocumentProbe}, so registering a new format never requires a new {@link FormatHint} and
     * never costs a second parse of the document.
     *
     * @param request the caller's request (policy, budget, cancellation, entry name)
     * @param bytes   the whole encoded entry, never {@code null}
     * @param probe   lazily parsed top-level keys; {@link DocumentProbe#EMPTY} for non-JSON input
     */
    default boolean acceptsDocument(ImportRequest request,byte[] bytes,DocumentProbe probe) throws java.io.IOException {
        return accepts(request.hint(),request.source().entry(),
                ByteBuffer.wrap(bytes,0,Math.min(bytes.length,64)).slice().asReadOnlyBuffer());
    }
}
