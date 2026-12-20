package dev.spm.core.render.cpu;

/** Maximum total bytes include fixed-stride entries and alignment padding. */
public record PageLimits(int records, int pages, int stride, int alignment, long bytes) {
    public PageLimits {
        if (records <= 0 || pages <= 0 || stride <= 0 || alignment <= 0 ||
                (alignment & (alignment - 1)) != 0 || stride % alignment != 0 || bytes < 0)
            throw new IllegalArgumentException("Invalid palette limits");
    }
}
