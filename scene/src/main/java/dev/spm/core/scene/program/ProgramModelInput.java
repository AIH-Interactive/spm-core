package dev.spm.core.scene.program;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A whole model's program-analysis input: clips, controllers, Molang functions and external writers.
 *
 * <p>Deliberately a flat value: it carries no host asset, no entity and no loader type, so the same
 * analyzer runs on a decoded model, on a fixture or on a re-import. Order is preserved everywhere
 * because diagnostics quote positions and the analyzer's site numbering follows input order.
 */
public record ProgramModelInput(
        List<ProgramClipInput> clips,
        List<ProgramControllerInput> controllers,
        Map<String, String> functions,
        List<String> externalControls) {

    public ProgramModelInput {
        Objects.requireNonNull(clips, "clips");
        for (ProgramClipInput clip : clips) {
            Objects.requireNonNull(clip, "clip");
        }
        clips = List.copyOf(clips);
        Objects.requireNonNull(controllers, "controllers");
        for (ProgramControllerInput controller : controllers) {
            Objects.requireNonNull(controller, "controller");
        }
        controllers = List.copyOf(controllers);
        Objects.requireNonNull(functions, "functions");
        Map<String, String> normalizedFunctions = new LinkedHashMap<>();
        functions.forEach((name, source) -> normalizedFunctions.put(
                Objects.requireNonNull(name, "function name"), Objects.requireNonNull(source, "function source")));
        functions = java.util.Collections.unmodifiableMap(normalizedFunctions);
        Objects.requireNonNull(externalControls, "externalControls");
        for (String source : externalControls) {
            Objects.requireNonNull(source, "externalControl");
        }
        externalControls = List.copyOf(externalControls);
    }

    public static ProgramModelInput empty() {
        return new ProgramModelInput(List.of(), List.of(), Map.of(), List.of());
    }

    /** Builder for adapters that assemble the input incrementally from a decoded model. */
    public static final class Builder {
        private final List<ProgramClipInput> clips = new ArrayList<>();
        private final List<ProgramControllerInput> controllers = new ArrayList<>();
        private final Map<String, String> functions = new LinkedHashMap<>();
        private final List<String> externalControls = new ArrayList<>();

        public Builder clip(ProgramClipInput clip) {
            this.clips.add(Objects.requireNonNull(clip));
            return this;
        }

        public Builder controller(ProgramControllerInput controller) {
            this.controllers.add(Objects.requireNonNull(controller));
            return this;
        }

        public Builder function(String name, String source) {
            this.functions.put(Objects.requireNonNull(name), Objects.requireNonNull(source));
            return this;
        }

        public Builder externalControl(String source) {
            this.externalControls.add(Objects.requireNonNull(source));
            return this;
        }

        public ProgramModelInput build() {
            return new ProgramModelInput(this.clips, this.controllers, this.functions, this.externalControls);
        }
    }
}
