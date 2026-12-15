package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import io.airlift.compress.zstd.ZstdInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** RFC 8878 framing validation followed by bounded pure-Java zstd decompression. */
final class ZstdChunkDecoder {
    private static final long MAGIC = 0xFD2FB528L;
    private static final long MAX_AIRCOMPRESSOR_WINDOW = 8L << 20;

    private ZstdChunkDecoder() {}

    static byte[] decode(byte[] stored, int offset, int length, int expectedSize, long maxBytes,
                         CancellationToken token) throws IOException {
        if (expectedSize < 0 || expectedSize > maxBytes) throw new MxcFormatException(
                MxcFormatException.Reason.LIMIT, "zstd logical size exceeds decode limit");
        List<int[]> frames = frames(stored, offset, length, maxBytes, token);
        if (frames.isEmpty()) throw malformed("zstd chunk has no standard frame");
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(expectedSize, 1 << 20));
        byte[] buffer = new byte[8192];
        for (int[] frame : frames) {
            token.check();
            int remaining = (int) Math.min(Integer.MAX_VALUE, maxBytes - output.size());
            try (var zstd = new ZstdInputStream(new ByteArrayInputStream(stored, frame[0], frame[1]))) {
                while (true) {
                    token.check();
                    int count = zstd.read(buffer);
                    if (count < 0) break;
                    if (count > remaining) throw new MxcFormatException(
                            MxcFormatException.Reason.LIMIT, "zstd logical content exceeds decode limit");
                    output.write(buffer, 0, count);
                    remaining -= count;
                }
            } catch (MxcFormatException failure) {
                throw failure;
            } catch (IOException | RuntimeException failure) {
                throw new MxcFormatException(MxcFormatException.Reason.MALFORMED, "Malformed zstd chunk", failure);
            }
        }
        if (output.size() != expectedSize) throw malformed(
                "zstd decoded size " + output.size() + " disagrees with descriptor " + expectedSize);
        return output.toByteArray();
    }

    /** Returns {@code [absoluteOffset, frameLength]} for every standard frame in the stored range. */
    private static List<int[]> frames(byte[] bytes, int offset, int length, long maxBytes,
                                      CancellationToken token) throws IOException {
        if (offset < 0 || length < 0 || offset > bytes.length - length) throw malformed("zstd stored range");
        int end = offset + length;
        int cursor = offset;
        List<int[]> standard = new ArrayList<>();
        while (cursor < end) {
            token.check();
            if (end - cursor < 4) throw malformed("Truncated zstd magic");
            long magic = littleInt(bytes, cursor) & 0xFFFFFFFFL;
            if (magic >= 0x184D2A50L && magic <= 0x184D2A5FL) {
                if (end - cursor < 8) throw malformed("Truncated zstd skippable frame");
                long size = littleInt(bytes, cursor + 4) & 0xFFFFFFFFL;
                long next = (long) cursor + 8 + size;
                if (next > end) throw malformed("zstd skippable frame exceeds stored size");
                cursor = (int) next;
                continue;
            }
            if (magic != MAGIC) throw malformed("Unknown zstd frame magic");
            int start = cursor;
            int descriptor = bytes[cursor + 4] & 255;
            if ((descriptor & 8) != 0) throw malformed("Reserved zstd frame descriptor bit is set");
            boolean singleSegment = (descriptor & 32) != 0;
            boolean checksum = (descriptor & 4) != 0;
            int dictionaryFlag = descriptor & 3;
            int fcsFlag = descriptor >>> 6;
            cursor += 5;
            if (!singleSegment) {
                if (cursor >= end) throw malformed("Truncated zstd window descriptor");
                int windowDescriptor = bytes[cursor++] & 255;
                long base = 1L << (10 + (windowDescriptor >>> 3));
                long window = base + (base >>> 3) * (windowDescriptor & 7);
                if (window > MAX_AIRCOMPRESSOR_WINDOW || window > maxBytes) {
                    throw malformed("zstd window exceeds supported/budgeted workspace");
                }
            }
            int dictionaryBytes = switch (dictionaryFlag) { case 0 -> 0; case 1 -> 1; case 2 -> 2; default -> 4; };
            if (cursor > end - dictionaryBytes) throw malformed("Truncated zstd dictionary id");
            long dictionaryId = 0;
            for (int i = 0; i < dictionaryBytes; i++) dictionaryId |= (bytes[cursor++] & 255L) << (i * 8);
            if (dictionaryId != 0) throw malformed("zstd external dictionaries are not accepted");
            int fcsBytes = fcsFlag == 0 ? (singleSegment ? 1 : 0) : 1 << fcsFlag;
            if (cursor > end - fcsBytes) throw malformed("Truncated zstd content size");
            long declared = 0;
            for (int i = 0; i < fcsBytes; i++) declared |= (bytes[cursor++] & 255L) << (i * 8);
            if (fcsBytes == 2) declared += 256;
            if (declared > maxBytes) throw new MxcFormatException(
                    MxcFormatException.Reason.LIMIT, "Advertised zstd content exceeds decode limit");
            boolean last;
            do {
                token.check();
                if (end - cursor < 3) throw malformed("Truncated zstd block header");
                int header = (bytes[cursor] & 255) | (bytes[cursor + 1] & 255) << 8
                        | (bytes[cursor + 2] & 255) << 16;
                last = (header & 1) != 0;
                int type = (header >>> 1) & 3;
                int blockSize = header >>> 3;
                if (type == 3 || blockSize > 131072) throw malformed("Invalid zstd block header");
                int payload = type == 1 ? 1 : blockSize;
                if (payload > end - cursor - 3) throw malformed("Truncated zstd block payload");
                cursor += 3 + payload;
            } while (!last);
            if (checksum) {
                if (end - cursor < 4) throw malformed("Truncated zstd checksum");
                cursor += 4;
            }
            standard.add(new int[] {start, cursor - start});
        }
        return standard;
    }

    private static int littleInt(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | (bytes[offset + 1] & 255) << 8
                | (bytes[offset + 2] & 255) << 16 | (bytes[offset + 3] & 255) << 24;
    }

    private static MxcFormatException malformed(String message) {
        return new MxcFormatException(MxcFormatException.Reason.MALFORMED, message);
    }
}
