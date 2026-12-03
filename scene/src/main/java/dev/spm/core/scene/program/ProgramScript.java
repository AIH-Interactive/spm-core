package dev.spm.core.scene.program;

import dev.spm.core.scene.MolangProgram;

/**
 * A parsed program expression with the host wrapper's exact classification rules: a blank source
 * is a legal constant zero, a numeric literal is classified as a constant (so the analyzer never
 * walks it as an expression), and a source the kernel parser rejects keeps its failure text
 * instead of silently evaluating to zero.
 *
 * <p>The analyzer works on sources, so it needs both the source text (for its own structural walk)
 * and the compiled {@link MolangProgram} it hands to the plan. Compiling once here is what keeps
 * "parse failure is not a valid zero" true while accepted plans carry no second parse.
 */
final class ProgramScript {

    private final String source;
    private final String failure;
    private final MolangProgram program;
    private final boolean constant;
    private final double constantValue;

    private ProgramScript(String source, String failure, MolangProgram program, boolean constant,
                          double constantValue) {
        this.source = source;
        this.failure = failure;
        this.program = program;
        this.constant = constant;
        this.constantValue = constantValue;
    }

    static ProgramScript compile(String source) {
        if (source == null || source.isBlank()) {
            return new ProgramScript("", null, MolangProgram.compile("0"), true, 0.0);
        }
        String trimmed = source.trim();
        try {
            double literal = Double.parseDouble(trimmed);
            if (Double.isFinite(literal)) {
                return new ProgramScript(source, null, MolangProgram.compile(trimmed), true, literal);
            }
        } catch (NumberFormatException ignored) {
            // Not a bare literal: compile it as an expression below.
        }
        try {
            return new ProgramScript(source, null, MolangProgram.compile(source), false, 0.0);
        } catch (RuntimeException error) {
            String message = error.getMessage() != null ? error.getMessage() : error.toString();
            return new ProgramScript(source, message, null, false, 0.0);
        }
    }

    String source() {
        return this.source;
    }

    /** Failure text of a rejected source, or {@code null} when it parsed. */
    String failure() {
        return this.failure;
    }

    boolean parsedSuccessfully() {
        return this.failure == null;
    }

    /** Compiled program; {@code null} only for a source the parser rejected. */
    MolangProgram program() {
        return this.program;
    }

    boolean isConstant() {
        return this.constant;
    }

    double constantValue() {
        return this.constantValue;
    }
}
