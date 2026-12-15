package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ResourceBudget;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Fully verified, immutable metadata of one complete inline YSGP2 container. */
public final class AssetContainer implements ChunkDataSource, AutoCloseable {
    private byte[] source;
    private final ResourceBudget.Reservation sourceCredit;
    private final byte[] containerId;
    private final String summary;
    private final ContainerVersion version;
    private final String schema;
    private final Map<Integer, String> schemaProperties;
    private final Map<String, ChunkInfo> chunks;
    private final List<ChunkInfo> orderedChunks;
    private final String firstOrdinaryChunkType;
    private final int alignmentShift;
    private final int preambleSize;
    private final int fileSize;

    AssetContainer(byte[] source, ResourceBudget.Reservation sourceCredit, byte[] containerId, String summary,
                   ContainerVersion version, String schema, Map<Integer, String> schemaProperties,
                   Map<String, ChunkInfo> chunks, List<ChunkInfo> orderedChunks, String firstOrdinaryChunkType,
                   int alignmentShift, int preambleSize, int fileSize) {
        this.source = source;
        this.sourceCredit = sourceCredit;
        this.containerId = containerId.clone();
        this.summary = summary;
        this.version = version;
        this.schema = schema;
        this.schemaProperties = Collections.unmodifiableMap(new LinkedHashMap<>(schemaProperties));
        this.chunks = Collections.unmodifiableMap(new LinkedHashMap<>(chunks));
        this.orderedChunks = List.copyOf(orderedChunks);
        this.firstOrdinaryChunkType = firstOrdinaryChunkType;
        this.alignmentShift = alignmentShift;
        this.preambleSize = preambleSize;
        this.fileSize = fileSize;
    }

    public byte[] containerId() { return containerId.clone(); }
    public String containerIdHex() { return java.util.HexFormat.of().formatHex(containerId); }
    public String summary() { return summary; }
    public ContainerVersion version() { return version; }
    public String rawVersion() { return version.toString(); }
    public String schema() { return schema; }
    public Map<Integer, String> schemaProperties() { return schemaProperties; }
    public String schemaProperty(int type) { return schemaProperties.get(type); }
    public String firstOrdinaryChunkType() { return firstOrdinaryChunkType; }
    public int alignmentShift() { return alignmentShift; }
    public int preambleSize() { return preambleSize; }
    public int fileSize() { return fileSize; }
    public List<ChunkInfo> chunksInOrder() { return orderedChunks; }
    public boolean hasChunk(String type) { return chunks.containsKey(type); }
    @Override public Set<String> chunkTypes() { return chunks.keySet(); }
    @Override public ChunkInfo descriptor(String type) { return chunks.get(Objects.requireNonNull(type)); }

    /** Returns the stored bytes after validating zero padding and exact bounds. */
    @Override public byte[] storedBytes(String type) throws IOException {
        ChunkInfo chunk = require(type);
        requireOpen();
        checkPadding(chunk);
        return Arrays.copyOfRange(source, chunk.offset(), chunk.offset() + chunk.size());
    }

    private byte[] storedView(ChunkInfo chunk) throws IOException {
        requireOpen();
        checkPadding(chunk);
        return source;
    }

    /**
     * Decodes, validates hash and exact logical size, and only then returns content charged to the
     * supplied budget. zstd/empty/media encodings are interpreted without guessing unknown codecs.
     */
    @Override public VerifiedPayload readLogical(String type, DecodePolicy policy, ResourceBudget budget,
                                                 CancellationToken token) throws IOException {
        Objects.requireNonNull(policy);
        Objects.requireNonNull(budget);
        Objects.requireNonNull(token);
        token.check();
        ChunkInfo chunk = require(type);
        byte[] storedView = storedView(chunk);
        if (chunk.isZstd()) {
            int decodedSize = chunk.decodeSize();
            if (decodedSize < 0) throw new MxcFormatException(MxcFormatException.Reason.MALFORMED,
                    "Negative zstd decodeSize: " + type);
            long maximum = Math.min(policy.maxExpandedBytes(), AssetContainerConstant.MAX_FILE_SIZE);
            ResourceBudget.Reservation credit = budget.reserve(decodedSize);
            byte[] logical;
            try {
                if (chunk.decodeSizeUnsigned() > maximum) throw new MxcFormatException(
                        MxcFormatException.Reason.LIMIT, "Decoded size exceeds expansion limit: " + type);
                logical = ZstdChunkDecoder.decode(storedView, chunk.offset(), chunk.size(), chunk.decodeSizeUnsigned(), maximum, token);
            } catch (IOException | RuntimeException failure) {
                credit.close();
                throw failure;
            }
            return verified(type, chunk, logical, credit);
        }
        // Image chunks hash the encoded bytes. The size word packs two 16-bit dimensions.
        if ("WEBP".equals(chunk.encoding()) || "AVIF".equals(chunk.encoding())) {
            long pixels = (long) (chunk.decodeSize() >>> 16) * (chunk.decodeSize() & 0xffff);
            if (chunk.decodeSize() != 0 && pixels == 0) {
                throw new MxcFormatException(MxcFormatException.Reason.MALFORMED, "Incomplete image dimensions: " + type);
            }
            if (pixels > policy.maxExpandedBytes() / 4) {
                throw new MxcFormatException(MxcFormatException.Reason.LIMIT, "Image exceeds expansion limit: " + type);
            }
        } else if (!chunk.encoding().isEmpty() && chunk.decodeSize() != 0) {
            throw new MxcFormatException(MxcFormatException.Reason.MALFORMED,
                    "Non-empty decoding for stored encoding: " + chunk.encoding());
        }
        if (chunk.size() > policy.maxExpandedBytes()) {
            throw new MxcFormatException(MxcFormatException.Reason.LIMIT, "Chunk exceeds expansion limit: " + type);
        }
        ResourceBudget.Reservation credit = budget.reserve(chunk.size());
        byte[] logical;
        try {
            logical = Arrays.copyOfRange(storedView, chunk.offset(), chunk.offset() + chunk.size());
        } catch (RuntimeException failure) {
            credit.close();
            throw failure;
        }
        return verified(type, chunk, logical, credit);
    }

    private VerifiedPayload verified(String type, ChunkInfo chunk, byte[] logical, ResourceBudget.Reservation credit)
            throws IOException {
        try {
            byte[] actual = dev.spm.core.codec.hash.Blake3.hash(logical);
            if (!java.security.MessageDigest.isEqual(actual, chunk.hash())) {
                throw new MxcFormatException(MxcFormatException.Reason.MALFORMED, "Incorrect logical chunk hash: " + type);
            }
            return new VerifiedPayload(logical, credit);
        } catch (IOException | RuntimeException | Error failure) {
            credit.close();
            throw failure;
        }
    }

    /** Verifies every ordinary chunk's stored bounds, logical size and BLAKE3 digest. */
    public void validateAll(DecodePolicy policy, ResourceBudget budget, CancellationToken token) throws IOException {
        for (ChunkInfo chunk : orderedChunks) {
            if (AssetContainerConstant.VERIFICATION_CHUNK_TYPE.equals(chunk.type())) continue;
            // Closing releases the per-chunk temporary admission after content is checked.
            readLogical(chunk.type(), policy, budget, token).close();
        }
    }

    private ChunkInfo require(String type) throws IOException {
        requireOpen();
        ChunkInfo chunk = chunks.get(type);
        if (chunk == null) throw new MxcFormatException(MxcFormatException.Reason.MALFORMED, "Unknown chunk type: " + type);
        return chunk;
    }

    private void checkPadding(ChunkInfo chunk) throws IOException {
        for (int i = chunk.offset() - chunk.alignSize(); i < chunk.offset(); i++) {
            if (source[i] != 0) throw new MxcFormatException(MxcFormatException.Reason.MALFORMED,
                    "Non-zero alignment padding before " + chunk.type());
        }
        if (chunk.offset() + chunk.size() > source.length) throw new MxcFormatException(
                MxcFormatException.Reason.MALFORMED, "Chunk data overflow: " + chunk.type());
    }

    private void requireOpen() {
        if (source == null) throw new IllegalStateException("Asset container is closed");
    }

    @Override public void close() {
        if (source == null) return;
        source = null;
        sourceCredit.close();
    }
}
