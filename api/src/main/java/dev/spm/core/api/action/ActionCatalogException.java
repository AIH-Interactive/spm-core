package dev.spm.core.api.action;

/**
 * Thrown when an action catalog document is malformed or violates a catalog invariant.
 *
 * <p>The catalog never degrades silently: an unknown channel, bone token, fallback target,
 * duplicate ID or a reordered ordinal rejects the whole document.
 */
public final class ActionCatalogException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /**
     * Creates an exception with a diagnostic message.
     *
     * @param message what was wrong and where
     */
    public ActionCatalogException(String message) {
        super(message);
    }

    /**
     * Creates an exception with a diagnostic message and an underlying cause.
     *
     * @param message what was wrong and where
     * @param cause the underlying failure
     */
    public ActionCatalogException(String message, Throwable cause) {
        super(message, cause);
    }
}
