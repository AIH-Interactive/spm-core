package dev.spm.core.scene;

/**
 * Conservative static classification for timeline scripts that may be called at a reduced
 * simulation rate without dropping authored presentation or side effects.
 *
 * <p>A clip qualifies only when it is a sub-step looping simulation (the existing TimelineBudget
 * shape), has no keyframe tracks or authored sound/particle cues, and every instruction is a
 * self-contained numeric computation over {@code v.*}/{@code t.*} plus math and the built-in
 * spring filters. Queries, host bindings, arbitrary functions, context writes, effects, random
 * helpers and opaque lambda-backed AST nodes all disqualify the clip. The check is deliberately
 * one-sided: an unknown construct falls back to the full-rate path.</p>
 */
final class TimelinePurity {
    private TimelinePurity() { }

    static boolean isPurePhysics(PoseAnimationLibrary.Clip clip) {
        if (clip == null || clip.loop() != PoseAnimationLibrary.Loop.LOOP
                || !Double.isFinite(clip.duration()) || clip.duration() <= 0
                || clip.duration() >= PoseClipTimeline.STEP_SECONDS
                || !clip.bones().isEmpty() || clip.events().isEmpty()) return false;
        for (PoseAnimationLibrary.Event event : clip.events()) {
            if (event.sound() != null || event.particle() != null) return false;
            var instructions = event.instructions();
            if (instructions == null || instructions.isEmpty()) return false;
            for (MolangProgram program : instructions) {
                if (program == null || program.root == null || !pure(program.root)) return false;
            }
        }
        return true;
    }

    private static boolean pure(MolangProgram.Node node) {
        if (node == null) return true;
        if (node.operation != null || node.nullable != null) return false;
        switch (node.kind) {
            case MolangProgram.K_LITERAL,
                 MolangProgram.K_VAR_SIMPLE, MolangProgram.K_VAR_2,
                 MolangProgram.K_TEMP_SIMPLE, MolangProgram.K_TEMP_2,
                 MolangProgram.K_ADD, MolangProgram.K_SUB, MolangProgram.K_MUL, MolangProgram.K_DIV,
                 MolangProgram.K_MOD, MolangProgram.K_NEG, MolangProgram.K_POS,
                 MolangProgram.K_ASSIGN_VAR_SIMPLE, MolangProgram.K_ASSIGN_VAR_2,
                 MolangProgram.K_ASSIGN_TEMP_SIMPLE, MolangProgram.K_ASSIGN_TEMP_2,
                 MolangProgram.K_SEQ, MolangProgram.K_TERNARY,
                 MolangProgram.K_NOT, MolangProgram.K_AND, MolangProgram.K_OR,
                 MolangProgram.K_COALESCE, MolangProgram.K_LT, MolangProgram.K_LE,
                 MolangProgram.K_GT, MolangProgram.K_GE, MolangProgram.K_EQ, MolangProgram.K_NE,
                 MolangProgram.K_MATH1, MolangProgram.K_MATH2, MolangProgram.K_MATH3,
                 MolangProgram.K_RETURN, MolangProgram.K_BREAK, MolangProgram.K_CONTINUE,
                 MolangProgram.K_LOOP -> {
                if (node.a != null && !pure(node.a)) return false;
                if (node.b != null && !pure(node.b)) return false;
                if (node.c != null && !pure(node.c)) return false;
                if (node.children != null) {
                    for (MolangProgram.Node child : node.children) {
                        if (!pure(child)) return false;
                    }
                }
                return true;
            }
            case MolangProgram.K_CALL_QUERY -> {
                // Only the stateful-in-kernel spring filters are part of a pure author simulation.
                // Host queries, random/perlin helpers, effects, ctrl.* and arbitrary fn.* are not.
                String name = node.s1 == null ? "" : node.s1;
                if (!name.equals("ysm.first_order") && !name.equals("ysm.second_order")) return false;
                if (node.children != null) {
                    for (MolangProgram.Node child : node.children) {
                        if (!pure(child)) return false;
                    }
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }
}
