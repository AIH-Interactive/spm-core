package dev.spm.core.api;

/**
 * Cheap, read-only view of a document's top-level keys, supplied to a content probe.
 *
 * <p>A format adapter decides whether it owns a document from what the document <em>says</em>, and
 * the orchestrator parses the document once and shares that view, so adding a format does not add a
 * second full parse of every candidate. {@link #hasKey(String)} is safe to call on malformed input:
 * a document that cannot be read as a JSON object simply has no keys.
 */
@FunctionalInterface
public interface DocumentProbe {
    /** True when the document is a JSON object carrying this exact top-level key. */
    boolean hasKey(String key);

    /** A probe for input that is not a JSON object at all. */
    DocumentProbe EMPTY = key -> false;
}
