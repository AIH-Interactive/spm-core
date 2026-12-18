package dev.spm.core.scene;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Conservative static classification for timeline scripts that may be called at a reduced
 * simulation rate without dropping authored presentation or side effects.
 *
 * <p>A clip qualifies when it is a sub-step looping simulation (the existing TimelineBudget shape)
 * with no authored sound/particle cues, and every instruction is a self-contained computation over
 * {@code v.*}/{@code t.*}, math, read-only queries/bindings ({@code query.*} / {@code ysm.*} /
 * {@code ctrl.*} / {@code tlm.*}), built-in spring filters, whitelisted read-only query functions
 * (such as {@code query.position_delta} / {@code ysm.bone_pivot_abs}), or pure author helper
 * functions ({@code fn.*}). Bone tracks on the clip still sample every frame independently of
 * timeline throttling. Effects, controller commands, context writes, and unknown host calls
 * disqualify the clip so they stay on the full-rate path.</p>
 */
final class TimelinePurity {
    private static final Set<String> PURE_CALL_QUERIES = Set.of(
            "ysm.first_order",
            "ysm.second_order",
            "query.mod.ysm.first_order",
            "query.mod.ysm.second_order",
            "ysm.perlin_noise",
            "query.position",
            "query.position_delta",
            "query.rotation_to_camera",
            "query.relative_block_has_all_tags",
            "query.relative_block_has_any_tag",
            "ysm.relative_block_name",
            "ysm.relative_block_name_any",
            "query.biome_has_all_tags",
            "query.biome_has_any_tag",
            "query.is_item_name_any",
            "query.equipped_item_all_tags",
            "query.equipped_item_any_tag",
            "query.max_durability",
            "query.remaining_durability",
            "query.get_equipped_item_name",
            "ysm.get_equipped_item_name",
            "ysm.equipped_enchantment_level",
            "ysm.effect_level",
            "ysm.mod_version",
            "ysm.keyboard",
            "ysm.mouse",
            "ysm.bone_rot",
            "ysm.bone_pos",
            "ysm.bone_scale",
            "ysm.bone_pivot_abs",
            "ysm.get_root_locator_offset",
            "host.query.equipment_empty"
    );

    private TimelinePurity() { }

    static boolean isPurePhysics(PoseAnimationLibrary.Clip clip) {
        return isPurePhysics(clip, Map.of());
    }

    static boolean isPurePhysics(PoseAnimationLibrary.Clip clip, Map<String, MolangProgram> functions) {
        if (clip == null || clip.loop() != PoseAnimationLibrary.Loop.LOOP
                || !Double.isFinite(clip.duration()) || clip.duration() <= 0
                || clip.duration() >= PoseClipTimeline.STEP_SECONDS
                || clip.events().isEmpty()) return false;
        Map<String, MolangProgram> fnTable = functions == null ? Map.of() : functions;
        Set<String> visitingFn = null;
        for (PoseAnimationLibrary.Event event : clip.events()) {
            if (event.sound() != null || event.particle() != null) return false;
            var instructions = event.instructions();
            if (instructions == null || instructions.isEmpty()) return false;
            for (MolangProgram program : instructions) {
                if (program == null || program.root == null) return false;
                if (visitingFn == null) visitingFn = new HashSet<>(4);
                if (!isPureNode(program.root, fnTable, visitingFn)) return false;
            }
        }
        return true;
    }

    private static boolean isPureNode(MolangProgram.Node node, Map<String, MolangProgram> functions, Set<String> visitingFn) {
        if (node == null) return true;
        if (node.operation != null || node.nullable != null) return false;
        switch (node.kind) {
            case MolangProgram.K_LITERAL, MolangProgram.K_TEXT, MolangProgram.K_ARG, MolangProgram.K_QUERY,
                 MolangProgram.K_BOUND, MolangProgram.K_FIELD, MolangProgram.K_VAR_SIMPLE, MolangProgram.K_VAR_2,
                 MolangProgram.K_TEMP_SIMPLE, MolangProgram.K_TEMP_2, MolangProgram.K_ADD, MolangProgram.K_SUB,
                 MolangProgram.K_MUL, MolangProgram.K_DIV, MolangProgram.K_MOD, MolangProgram.K_NEG,
                 MolangProgram.K_POS, MolangProgram.K_ASSIGN_VAR_SIMPLE, MolangProgram.K_ASSIGN_VAR_2,
                 MolangProgram.K_ASSIGN_TEMP_SIMPLE, MolangProgram.K_ASSIGN_TEMP_2, MolangProgram.K_SEQ,
                 MolangProgram.K_TERNARY, MolangProgram.K_NOT, MolangProgram.K_AND, MolangProgram.K_OR,
                 MolangProgram.K_COALESCE, MolangProgram.K_LT, MolangProgram.K_LE, MolangProgram.K_GT,
                 MolangProgram.K_GE, MolangProgram.K_EQ, MolangProgram.K_NE, MolangProgram.K_MATH1,
                 MolangProgram.K_MATH2, MolangProgram.K_MATH3, MolangProgram.K_RETURN, MolangProgram.K_BREAK,
                 MolangProgram.K_CONTINUE, MolangProgram.K_LOOP -> {
                if (node.a != null && !isPureNode(node.a, functions, visitingFn)) return false;
                if (node.b != null && !isPureNode(node.b, functions, visitingFn)) return false;
                if (node.c != null && !isPureNode(node.c, functions, visitingFn)) return false;
                if (node.children != null) {
                    for (MolangProgram.Node child : node.children) {
                        if (!isPureNode(child, functions, visitingFn)) return false;
                    }
                }
                return true;
            }
            case MolangProgram.K_CALL_FN -> {
                if (node.children != null) {
                    for (MolangProgram.Node child : node.children) {
                        if (!isPureNode(child, functions, visitingFn)) return false;
                    }
                }
                String fnName = node.s1;
                MolangProgram target = fnName == null ? null : functions.get(fnName);
                if (target == null) return node.flag;
                if (!visitingFn.add(fnName)) return true;
                try {
                    return target.root == null || isPureNode(target.root, functions, visitingFn);
                } finally {
                    visitingFn.remove(fnName);
                }
            }
            case MolangProgram.K_CALL_QUERY -> {
                String name = node.s1 == null ? "" : node.s1;
                if (!PURE_CALL_QUERIES.contains(name)) return false;
                if (node.children != null) {
                    for (MolangProgram.Node child : node.children) {
                        if (!isPureNode(child, functions, visitingFn)) return false;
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
