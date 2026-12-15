package dev.spm.core.format.mxc;

import java.util.Arrays;
import java.util.Objects;

/** Immutable chunk-table descriptor with a defensive 32-byte hash snapshot. */
public final class ChunkInfo {
    private final String type;
    private final String encoding;
    private final int offset;
    private final int size;
    private final int decodeSize;
    private final int flags;
    private final int alignSize;
    private final int alignmentShift;
    private final byte[] hash;

    public ChunkInfo(String type, String encoding, int offset, int size, int decodeSize, int flags,
                     int alignSize, int alignmentShift, byte[] hash) {
        this.type = Objects.requireNonNull(type);
        this.encoding = Objects.requireNonNull(encoding);
        if (offset < 0 || size < 0 || alignSize < 0 || alignmentShift < 0 || alignmentShift > MAX_SHIFT) {
            throw new IllegalArgumentException("Invalid chunk descriptor");
        }
        this.offset = offset;
        this.size = size;
        this.decodeSize = decodeSize;
        this.flags = flags;
        this.alignSize = alignSize;
        this.alignmentShift = alignmentShift;
        Objects.requireNonNull(hash);
        if (hash.length != AssetContainerConstant.HASH_SIZE) throw new IllegalArgumentException("Chunk hash length");
        this.hash = hash.clone();
    }
    private static final int MAX_SHIFT = 8;

    public String type() { return type; }
    public String encoding() { return encoding; }
    public int offset() { return offset; }
    public int size() { return size; }
    public int decodeSize() { return decodeSize; }
    public long decodeSizeUnsigned() { return Integer.toUnsignedLong(decodeSize); }
    public int flags() { return flags; }
    public int alignSize() { return alignSize; }
    public int alignmentShift() { return alignmentShift; }
    public byte[] hash() { return hash.clone(); }
    public boolean isZstd() { return AssetContainerConstant.ZSTD.equals(encoding); }
    public boolean isDirect() { return encoding.isEmpty(); }

    @Override public boolean equals(Object other) {
        return other instanceof ChunkInfo chunk && type.equals(chunk.type) && encoding.equals(chunk.encoding)
                && offset == chunk.offset && size == chunk.size && decodeSize == chunk.decodeSize
                && flags == chunk.flags && alignSize == chunk.alignSize
                && alignmentShift == chunk.alignmentShift && Arrays.equals(hash, chunk.hash);
    }
    @Override public int hashCode() {
        return Objects.hash(type, encoding, offset, size, decodeSize, flags, alignSize, alignmentShift) * 31
                + Arrays.hashCode(hash);
    }
}
