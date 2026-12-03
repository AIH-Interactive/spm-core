package dev.spm.core.scene.program;

import java.util.List;
import java.util.Objects;

import dev.spm.core.scene.CodedLoopMode;

/**
 * One decoded animation clip as the program analyzer sees it: no host asset type, no raw model.
 *
 * <p>{@code resource} is the clip's stable identity inside the model ({@code file/clipName}); the
 * analyzer uses it verbatim in diagnostics and as the key of the accepted plan, so a host must
 * keep the same spelling across a reload or the plan identity changes.
 *
 * <p>Expression order is semantic. {@code allExpressions} is every expression the clip owns in
 * evaluation order, and {@code poseExpressions} is the subset that is not a timeline statement
 * (keyframe channels and a clip-level blend weight). The analyzer marks an expression as a
 * timeline site only when it is not consumed by {@code poseExpressions}, counting duplicates.
 *
 * <p>{@code lengthSeconds} is not validated here: a non-finite or non-positive period is a
 * diagnostic ("not a fixed periodic timeline") rather than an exception, because a decode problem
 * must never abort the whole model.
 */
public record ProgramClipInput(
        String resource,
        String animationName,
        double lengthSeconds,
        CodedLoopMode loopMode,
        boolean stableAttachmentGraph,
        boolean hasNonZeroEventTime,
        boolean hasSoundEffects,
        List<String> timelineStatements,
        List<String> allExpressions,
        List<String> poseExpressions) {

    public ProgramClipInput {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(animationName, "animationName");
        Objects.requireNonNull(loopMode, "loopMode");
        timelineStatements = copyOf(timelineStatements, "timelineStatements");
        allExpressions = copyOf(allExpressions, "allExpressions");
        poseExpressions = copyOf(poseExpressions, "poseExpressions");
    }

    /** True when the clip carries at least one timeline statement to port into a program. */
    public boolean hasTimelineStatements() {
        return !this.timelineStatements.isEmpty();
    }

    private static List<String> copyOf(List<String> values, String name) {
        Objects.requireNonNull(values, name);
        for (String value : values) {
            Objects.requireNonNull(value, name + " element");
        }
        return List.copyOf(values);
    }
}
