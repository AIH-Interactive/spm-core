package dev.spm.core.render.cpu;

/** Index offsets are elements within a section. State includes any ordering barrier. */
public record DrawCommand(int section, int page, int material, int part, int state,
                          boolean transparent, int firstIndex, int indexCount) {
    public DrawCommand {
        if (section < 0 || page < 0 || material < 0 || part < 0 || firstIndex < 0 ||
                indexCount <= 0 || firstIndex % 3 != 0 || indexCount % 3 != 0)
            throw new IllegalArgumentException("Invalid triangle range");
        Math.addExact(firstIndex, indexCount);
    }

    DrawCommand resize(int count) {
        return new DrawCommand(section, page, material, part, state, transparent, firstIndex, count);
    }
}
