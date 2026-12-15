package dev.spm.core.format.mxc;

import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonBoolean;
import dev.spm.core.api.ModelDocument.JsonNumber;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Projects mxc animation/control programs into the archival Bedrock-shaped scene JSON already
 * consumed by Core's scene compiler. Source programs (format=0) pass through verbatim. Bytecode is
 * translated once at import when the optional public decoder is present.
 */
final class MxcSceneProjection {
    private final java.util.Map<String,Integer> failures = new java.util.LinkedHashMap<>();
    private long translated;
    private boolean missing;
    String diagnostics() { return "translated="+translated+", failures="+failures; }
    private long sourcePrograms;
    private long bytecodePrograms;
    private long unsupportedPrograms;

    long sourcePrograms() { return sourcePrograms; }
    long bytecodePrograms() { return bytecodePrograms; }
    long unsupportedPrograms() { return unsupportedPrograms; }

    JsonObject project(MxcSchema.ModelData data) throws IOException {
        Map<String, JsonValue> animations = new LinkedHashMap<>();
        for (var file : data.animationFiles().values()) {
            for (var clip : file.animations()) {
                animations.putIfAbsent(clip.name(), animation(clip));
            }
        }
        Map<String, JsonValue> controllers = new LinkedHashMap<>();
        for (var file : data.animationControllers().values()) {
            for (var controller : file.controllers()) {
                controllers.putIfAbsent(controller.name(), controller(controller));
            }
        }
        Map<String, JsonValue> root = new LinkedHashMap<>();
        root.put("animation_interpolation_profile", new JsonString("MXC_0_1_X"));
        root.put("animations", new JsonObject(animations));
        root.put("animation_controllers", new JsonObject(controllers));
        return new JsonObject(root);
    }

    JsonObject functions(MxcSchema.StringData data) {
        if (data == null) return new JsonObject(Map.of());
        Map<String, JsonValue> values = new LinkedHashMap<>();
        for (var function : data.userFunctions()) {
            values.putIfAbsent(function.name(), new JsonString(programValue(function.body(), false)));
        }
        return new JsonObject(values);
    }

    /** Projects settings programs too, so config-form bytecode is diagnosed rather than hidden. */
    JsonObject settings(MxcSchema.Settings settings) {
        if (settings == null) return new JsonObject(Map.of());
        Map<String, JsonValue> root = new LinkedHashMap<>();
        if (settings.defaultTexture() != null) root.put("default_texture", new JsonString(settings.defaultTexture()));
        if (settings.previewAnimation() != null) root.put("preview_animation", new JsonString(settings.previewAnimation()));
        root.put("disable_preview_rotation", new JsonBoolean(settings.disablePreviewRotation()));
        List<JsonValue> buttons = new ArrayList<>();
        for (var button : settings.extraAnimationButtons()) {
            Map<String, JsonValue> b = new LinkedHashMap<>();
            b.put("id", new JsonString(button.id()));
            b.put("name", new JsonString(button.name()));
            b.put("sound", new JsonString(button.sound()));
            List<JsonValue> forms = new ArrayList<>();
            for (var form : button.configForms()) {
                Map<String, JsonValue> f = new LinkedHashMap<>();
                f.put("type", new JsonString(form.type()));
                f.put("title", new JsonString(form.title()));
                f.put("description", new JsonString(form.description()));
                f.put("read_program", new JsonString(programValue(form.readProgram(), false)));
                f.put("write_program", new JsonString(programValue(form.writeProgram(), false)));
                f.put("step", number(form.step()));
                f.put("min", number(form.min()));
                f.put("max", number(form.max()));
                List<JsonValue> labels = new ArrayList<>();
                for (var label : form.labels()) {
                    Map<String, JsonValue> l = new LinkedHashMap<>();
                    l.put("name", new JsonString(label.name()));
                    l.put("action_program", new JsonString(programValue(label.actionProgram(), false)));
                    labels.add(new JsonObject(l));
                }
                f.put("labels", new JsonArray(labels));
                forms.add(new JsonObject(f));
            }
            b.put("config_forms", new JsonArray(forms));
            buttons.add(new JsonObject(b));
        }
        root.put("extra_animation_buttons", new JsonArray(buttons));
        return new JsonObject(root);
    }

    private JsonObject animation(MxcSchema.Animation clip) throws IOException {
        Map<String, JsonValue> result = new LinkedHashMap<>();
        float length = clip.length();
        if (length == Float.POSITIVE_INFINITY) result.put("animation_length", new JsonString("Infinity"));
        else result.put("animation_length", number(length / 20.0));
        int loop = clip.loop() == null ? 0 : clip.loop();
        JsonValue loopValue = switch (loop) {
            case 0, 2 -> new JsonBoolean(false);
            case 1 -> new JsonBoolean(true);
            case 3 -> new JsonString("hold_on_last_frame");
            default -> new JsonString("mxc_loop_" + loop);
        };
        result.put("loop", loopValue);
        if (clip.blendWeight() != null) result.put("blend_weight", expression(clip.blendWeight()));
        Map<String, JsonValue> bones = new LinkedHashMap<>();
        for (var bone : clip.boneAnimations()) {
            Map<String, JsonValue> channels = new LinkedHashMap<>();
            if (!bone.rotation().isEmpty()) channels.put("rotation", track(bone.rotation(), "rotation"));
            if (!bone.position().isEmpty()) channels.put("position", track(bone.position(), "position"));
            if (!bone.scale().isEmpty()) channels.put("scale", track(bone.scale(), "scale"));
            bones.putIfAbsent(bone.boneName(), new JsonObject(channels));
        }
        result.put("bones", new JsonObject(bones));

        Map<String, JsonValue> instructions = new LinkedHashMap<>();
        for (var frame : clip.instructionKeyframes()) {
            if (!Float.isFinite(frame.startTick())) continue;
            String time = timeKey(frame.startTick());
            List<JsonValue> lines = instructions.get(time) instanceof JsonArray existing
                    ? new ArrayList<>(existing.values()) : new ArrayList<>();
            for (var program : frame.programs()) lines.add(new JsonString(programValue(program, false)));
            instructions.put(time, new JsonArray(lines));
        }
        if (!instructions.isEmpty()) result.put("timeline", new JsonObject(instructions));

        Map<String, JsonValue> sounds = new LinkedHashMap<>();
        for (var frame : clip.soundKeyframes()) {
            if (!Float.isFinite(frame.startTick())) continue;
            // Preserve the established v3 dumper behavior: one selector per timestamp, last wins.
            sounds.put(timeKey(frame.startTick()), new JsonString(frame.data()));
        }
        if (!sounds.isEmpty()) result.put("sound_effects", new JsonObject(sounds));
        return new JsonObject(result);
    }

    private JsonObject track(List<MxcSchema.BoneKeyFrame> frames, String channel) throws IOException {
        Map<String, JsonValue> result = new LinkedHashMap<>();
        var duplicateTimes = new java.util.HashSet<String>();
        for (var frame : frames) {
            if (!Float.isFinite(frame.startTick())) {
                throw new MxcFormatException(MxcFormatException.Reason.MALFORMED,
                        "Non-finite animation keyframe tick in " + channel);
            }
            String time = timeKey(frame.startTick());
            String mode = frame.easingType() == 2 ? "catmullrom" : "linear";
            JsonArray pre = vector(frame.pre(), channel);
            JsonArray post = frame.post().isEmpty() ? null : vector(frame.post(), channel);
            boolean same = post == null || pre.equals(post);
            JsonValue projected;
            if ("linear".equals(mode) && same) projected = pre;
            else {
                Map<String, JsonValue> entry = new LinkedHashMap<>();
                entry.put("pre", pre);
                if (post != null) entry.put("post", post);
                entry.put("lerp_mode", new JsonString(mode));
                projected = new JsonObject(entry);
            }
            JsonValue previous = result.get(time);
            if (previous == null) result.put(time, projected);
            else {
                List<JsonValue> duplicates = new ArrayList<>();
                if (duplicateTimes.contains(time)) duplicates.addAll(((JsonArray) previous).values());
                else {
                    duplicates.add(previous);
                    duplicateTimes.add(time);
                }
                duplicates.add(projected);
                result.put(time, new JsonArray(duplicates));
            }
        }
        return new JsonObject(result);
    }

    private JsonArray vector(List<MxcSchema.ExpressionValue> values, String channel) throws IOException {
        if (values.size() != 3) throw new MxcFormatException(MxcFormatException.Reason.MALFORMED,
                "Animation " + channel + " vector must have three components");
        List<JsonValue> result = new ArrayList<>(3);
        for (var value : values) result.add(expression(value));
        return new JsonArray(result);
    }

    private JsonValue expression(MxcSchema.ExpressionValue value) {
        if (value.num() != null) return number(value.num());
        if (value.program() == null) return new JsonNumber(0);
        var program = value.program();
        if (program.format() == 0 && program.hasSource()) {
            sourcePrograms++;
            return new JsonString(program.source());
        }
        String result = translate(program);
        return result == null ? new JsonNumber(0) : new JsonString(result);
    }

    /** A textual program slot degrades to constant zero; blank conditions retain their authored true default. */
    private String programValue(MxcSchema.Program program, boolean condition) {
        if (program == null) return condition ? "1" : "0";
        if (program.format() == 0 && program.hasSource()) {
            String source = program.source();
            if (!source.isEmpty()) sourcePrograms++;
            if (condition && source.isBlank()) return "1";
            return source;
        }
        String result = translate(program);
        return result == null ? "0" : result;
    }

    private String translate(MxcSchema.Program program) {
        String reason = "unknown format";
        if (program.format() == 1) {
            reason = "Semaweave decoder unavailable";
            if (!missing) {
                try {
                    String result = MxcProgramTranslator.translate(program.bytecode());
                    translated++;
                    return result;
                } catch (IllegalArgumentException failure) {
                    reason = failure.getMessage();
                    missing = "Semaweave decoder unavailable".equals(reason);
                }
            }
            bytecodePrograms++;
        } else unsupportedPrograms++;
        failures.merge(reason,1,Integer::sum);
        return null;
    }

    private JsonObject controller(MxcSchema.AnimationController controller) throws IOException {
        Map<String, JsonValue> result = new LinkedHashMap<>();
        if (controller.defaultState() != null && !controller.defaultState().isBlank()) {
            result.put("initial_state", new JsonString(controller.defaultState()));
        }
        Map<String, JsonValue> states = new LinkedHashMap<>();
        for (var state : controller.states()) states.putIfAbsent(state.name(), state(state));
        result.put("states", new JsonObject(states));
        return new JsonObject(result);
    }

    private JsonObject state(MxcSchema.State state) throws IOException {
        Map<String, JsonValue> result = new LinkedHashMap<>();
        List<JsonValue> animations = new ArrayList<>();
        for (var binding : state.animations()) {
            animations.add(new JsonObject(Map.of(binding.name(),
                    new JsonString(programValue(binding.condition(), true)))));
        }
        List<JsonValue> transitions = new ArrayList<>();
        for (var transition : state.transitions()) {
            transitions.add(new JsonObject(Map.of(transition.dst(),
                    new JsonString(programValue(transition.condition(), true)))));
        }
        result.put("animations", new JsonArray(animations));
        result.put("transitions", new JsonArray(transitions));
        List<JsonValue> entry = new ArrayList<>(), exit = new ArrayList<>();
        for (var program : state.onEntry()) entry.add(new JsonString(programValue(program, false)));
        for (var program : state.onExit()) exit.add(new JsonString(programValue(program, false)));
        result.put("on_entry", new JsonArray(entry));
        result.put("on_exit", new JsonArray(exit));
        if (state.blendTransition() != null) {
            var blend = state.blendTransition();
            if (blend.linearLength() != null) result.put("blend_transition", number(blend.linearLength()));
            else if (!blend.points().isEmpty()) {
                Map<String, JsonValue> points = new LinkedHashMap<>();
                for (var point : blend.points()) points.put(keyNumber(point.key()), number(point.value()));
                result.put("blend_transitions", new JsonObject(points));
            }
        }
        if (Boolean.TRUE.equals(state.blendViaShortestPath())) {
            result.put("blend_via_shortest_path", new JsonBoolean(true));
        }
        if (!state.soundEffects().isEmpty()) {
            List<JsonValue> sounds = new ArrayList<>();
            for (String sound : state.soundEffects()) sounds.add(new JsonString(sound));
            result.put("sound_effects", new JsonArray(sounds));
        }
        return new JsonObject(result);
    }

    private static JsonNumber number(double value) {
        if (!Double.isFinite(value)) return new JsonNumber(0);
        return new JsonNumber(value == 0 ? 0 : value);
    }

    private static String timeKey(float ticks) {
        return keyNumber(ticks / 20.0);
    }

    private static String keyNumber(double value) {
        if (value == 0) return "0";
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
