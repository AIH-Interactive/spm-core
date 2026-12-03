package dev.spm.core.scene.program;

/**
 * Diagnostic sink for the analyzer, the runtime and the physics graph; the default is a no-op.
 *
 * <p>Messages use SLF4J-style {@code {}} placeholders because the host adapter forwards them to
 * its own logger unchanged; a kernel-only caller can pass {@link #noop()} and pay nothing.
 * Arguments are already-computed values, never lazily evaluated, so a logging decision cannot
 * change program behaviour.
 *
 * <p>The two warning entry points are deliberately spelled differently rather than overloaded:
 * a {@code warn(String, Object...)} next to {@code warn(String, Throwable, Object...)} is
 * ambiguous at every call site that passes a {@code Throwable} as its first argument, and a silent
 * ambiguity in a diagnostic API is worse than a longer name.
 */
@FunctionalInterface
public interface ProgramLogger {

    /** Drops every message. */
    ProgramLogger NOOP = (format, arguments) -> { };

    /** Reports one informational message; {@code arguments} fill the {@code {}} placeholders. */
    void info(String format, Object... arguments);

    /** Reports a condition the operator should see once, without an associated exception. */
    default void warn(String format, Object... arguments) {
        info(format, arguments);
    }

    /** Reports a failed step that kept the previous snapshot. The default forwards as info. */
    default void warnFailure(String format, Throwable failure, Object... arguments) {
        info(format + " (" + failure + ")", arguments);
    }

    /** Shared no-op instance. */
    static ProgramLogger noop() {
        return NOOP;
    }
}
