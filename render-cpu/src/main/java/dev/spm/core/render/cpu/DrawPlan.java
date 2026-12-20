package dev.spm.core.render.cpu;

import java.util.List;

public record DrawPlan(List<DrawCommand> commands) {
    public DrawPlan { commands = List.copyOf(commands); }
    public long indexCount() { return commands.stream().mapToLong(DrawCommand::indexCount).sum(); }
}
