package dev.spm.core.format.mxc;

import java.io.IOException;

/** Typed failure from the strict mxc container/schema readers. */
public final class MxcFormatException extends IOException {
    private static final long serialVersionUID = 1L;

    public enum Reason { MALFORMED, UNSUPPORTED_VERSION, UNSUPPORTED_FEATURE, LIMIT }

    private final Reason reason;

    public MxcFormatException(Reason reason, String message) {
        super(message);
        this.reason = java.util.Objects.requireNonNull(reason);
    }

    public MxcFormatException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = java.util.Objects.requireNonNull(reason);
    }

    public Reason reason() { return reason; }
}
