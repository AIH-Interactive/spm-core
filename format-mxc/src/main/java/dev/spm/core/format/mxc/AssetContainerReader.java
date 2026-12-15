package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.codec.hash.Blake3;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Strict complete-inline reader for the YSGP2 asset container. */
public final class AssetContainerReader {
    private AssetContainerReader() {}

    /** Parses one complete self-contained container, verifies its preamble and charges retained bytes. */
    public static AssetContainer read(byte[] input, DecodePolicy policy, ResourceBudget budget, CancellationToken token)
            throws IOException {
        java.util.Objects.requireNonNull(input);
        java.util.Objects.requireNonNull(policy);
        java.util.Objects.requireNonNull(budget);
        java.util.Objects.requireNonNull(token);
        token.check();
        long maximum = Math.min(AssetContainerConstant.MAX_FILE_SIZE, policy.maxInputBytes());
        if (input.length > maximum) throw new MxcFormatException(MxcFormatException.Reason.LIMIT,
                "Container input exceeds size limit");
        Parsed parsed = parse(input, policy, token);
        ResourceBudget.Reservation credit = budget.reserve(input.length);
        byte[] owned = null;
        try {
            owned = input.clone();
            return new AssetContainer(owned, credit, parsed.containerId, parsed.summary, parsed.version,
                    parsed.schema, parsed.properties, parsed.chunks, parsed.ordered, parsed.firstOrdinary,
                    parsed.alignmentShift, parsed.preambleSize, input.length);
        } catch (RuntimeException | Error failure) {
            credit.close();
            throw failure;
        }
    }

    private static Parsed parse(byte[] source, DecodePolicy policy, CancellationToken token) throws IOException {
        byte[] magic = AssetContainerConstant.magic();
        if (source.length < magic.length + 1 + AssetContainerConstant.HEADER_SIZE) {
            throw malformed("Container is too short");
        }
        if (!Arrays.equals(magic, Arrays.copyOf(source, magic.length))) throw malformed("Invalid container magic");
        int summaryEnd = magic.length;
        int summaryLimit = magic.length + AssetContainerConstant.MAX_SUMMARY_SIZE;
        while (summaryEnd < source.length && source[summaryEnd] != 0) {
            if (summaryEnd >= summaryLimit) throw malformed("Container summary exceeds 16 KiB");
            summaryEnd++;
        }
        if (summaryEnd >= source.length) throw malformed("Unterminated container summary");
        String summary = decodeUtf8(source, magic.length, summaryEnd - magic.length, "summary", policy, token);
        int headerOffset = summaryEnd + 1;
        if (headerOffset > source.length - AssetContainerConstant.HEADER_SIZE) throw malformed("Truncated container header");
        int headerSize = u16(source, headerOffset);
        if (headerSize < AssetContainerConstant.HEADER_SIZE) throw malformed("Header size is smaller than 64");
        if ((long) headerOffset + headerSize > source.length) throw malformed("Header overflows input");
        ContainerVersion version = new ContainerVersion(source[headerOffset + 2] & 255,
                u16(source, headerOffset + 3), u16(source, headerOffset + 5),
                fixedString(source, headerOffset + 7, AssetContainerConstant.HEADER_QUALIFIER_SIZE, "version qualifier"));
        if (!version.accepted()) throw new MxcFormatException(MxcFormatException.Reason.UNSUPPORTED_VERSION,
                "Unsupported container version: " + version);
        String schema = fixedString(source, headerOffset + 20, AssetContainerConstant.HEADER_SCHEMA_SIZE, "schema");
        int propertyCount = signedU16(source, headerOffset + 52);
        int chunkCount = signedU16(source, headerOffset + 54);
        int propertySize = i32(source, headerOffset + 56);
        int tableSize = i32(source, headerOffset + 60);
        if (propertyCount < 0 || propertyCount > AssetContainerConstant.MAX_SCHEMA_PROPERTIES) throw malformed("Invalid schema property count");
        if (chunkCount < 1 || chunkCount > AssetContainerConstant.MAX_CHUNK_COUNT) throw malformed("Invalid chunk count");
        if (propertySize < 0 || tableSize < 0) throw malformed("Negative metadata region size");
        long tlvOffset = (long) headerOffset + headerSize;
        long tableOffset = tlvOffset + propertySize;
        long dataOffset = tableOffset + tableSize;
        if (tableOffset > source.length || dataOffset > source.length) throw malformed("Metadata region overflows input");
        if (dataOffset > source.length) throw malformed("Container descriptor exceeds input");
        int cursor = (int) tlvOffset;
        int tableEnd = (int) tableOffset;
        Map<Integer, String> properties = new LinkedHashMap<>();
        for (int i = 0; i < propertyCount; i++) {
            token.check();
            if (cursor > tableEnd - 2) throw malformed("Truncated schema property type");
            int type = (short) u16(source, cursor);
            cursor += 2;
            if (type < 0) throw malformed("Negative schema property type");
            ShortString value = shortString(source, cursor, tableEnd, policy, token);
            cursor = value.next;
            if (properties.put(type, value.value) != null) throw malformed("Duplicate schema property type " + type);
        }
        if (cursor != tableEnd) throw malformed("Schema property region has trailing bytes");
        cursor = (int) tableOffset;
        int tableLimit = (int) dataOffset;
        Map<String, ChunkInfo> chunks = new LinkedHashMap<>();
        var ordered = new java.util.ArrayList<ChunkInfo>();
        long current = dataOffset;
        String firstOrdinary = null;
        int globalAlignmentShift = 0;
        for (int index = 0; index < chunkCount; index++) {
            token.check();
            ShortString type = shortString(source, cursor, tableLimit, policy, token);
            cursor = type.next;
            ShortString encoding = shortString(source, cursor, tableLimit, policy, token);
            cursor = encoding.next;
            if (cursor > tableLimit - (13 + AssetContainerConstant.HASH_SIZE)) throw malformed("Truncated chunk descriptor");
            int size = i32(source, cursor); cursor += 4;
            int decodeSize = i32(source, cursor); cursor += 4;
            int flags = i32(source, cursor); cursor += 4;
            int shift = source[cursor++] & 255;
            if (shift > AssetContainerConstant.MAX_CHUNK_ALIGN_SHIFT) throw malformed("Illegal chunk alignment shift");
            byte[] hash = Arrays.copyOfRange(source, cursor, cursor + AssetContainerConstant.HASH_SIZE);
            cursor += AssetContainerConstant.HASH_SIZE;
            if (size < 0) throw malformed("Negative chunk size: " + type.value);
            long alignment = 1L << shift;
            long padding = (alignment - current % alignment) % alignment;
            long offset = current + padding;
            if (offset > Integer.MAX_VALUE) throw malformed("Chunk offset overflow");
            if (flags != 0) throw malformed("Non-zero chunk flags: " + type.value);
            if (index == 0) {
                if (!AssetContainerConstant.VERIFICATION_CHUNK_TYPE.equals(type.value)) throw malformed("Verification is not first");
                for (byte value : hash) if (value != 0) throw malformed("Verification descriptor hash must be zero");
            } else if (index == 1) {
                if (!type.value.equals("manifest") || !encoding.value.isEmpty() || size == 0) {
                    throw malformed("Manifest must be the non-empty direct chunk immediately after verification");
                }
                firstOrdinary = type.value;
            }
            ChunkInfo info = new ChunkInfo(type.value, encoding.value, (int) offset, size, decodeSize, flags,
                    (int) padding, shift, hash);
            if (chunks.put(type.value, info) != null) throw malformed("Duplicate chunk type: " + type.value);
            ordered.add(info);
            globalAlignmentShift = Math.max(globalAlignmentShift, shift);
            current = offset + size;
            if (current > AssetContainerConstant.MAX_FILE_SIZE || current > source.length) {
                throw malformed("Chunk payload overflows container: " + type.value);
            }
        }
        if (cursor != tableLimit) throw malformed("Chunk table has trailing bytes");
        if (current != source.length) throw malformed("Container has trailing or truncated chunk payload data");
        for (ChunkInfo info : ordered) {
            for (int i = info.offset() - info.alignSize(); i < info.offset(); i++) {
                if (source[i] != 0) throw malformed("Non-zero chunk alignment padding");
            }
        }
        ChunkInfo verification = chunks.get(AssetContainerConstant.VERIFICATION_CHUNK_TYPE);
        if (verification.alignmentShift() != 0 || verification.decodeSize() != 0 || verification.flags() != 0) {
            throw malformed("Illegal verification descriptor");
        }
        if (verification.encoding().equals(AssetContainerConstant.SIGN_NAME)) {
            throw new MxcFormatException(MxcFormatException.Reason.UNSUPPORTED_FEATURE,
                    "ED25519 container verification is not supported");
        }
        if (!verification.encoding().equals(AssetContainerConstant.HASH_NAME)) throw malformed("Unknown verification method");
        if (verification.size() < AssetContainerConstant.VERIFICATION_PAYLOAD_HEADER_SIZE) throw malformed("Verification payload too small");
        if (verification.offset() != tableLimit) throw malformed("Verification payload is not at chunkDataOffset");
        int signLength = u16(source, verification.offset() + AssetContainerConstant.HASH_SIZE);
        if (verification.size() != AssetContainerConstant.VERIFICATION_PAYLOAD_HEADER_SIZE + signLength) {
            throw malformed("Verification signLength disagrees with descriptor size");
        }
        byte[] expected = Arrays.copyOfRange(source, verification.offset(),
                verification.offset() + AssetContainerConstant.HASH_SIZE);
        byte[] actual = Blake3.hash(source, 0, tableLimit);
        if (!MessageDigest.isEqual(expected, actual)) throw malformed("Container BLAKE3 verification failed");
        int preambleSize = verification.offset() + verification.size();
        return new Parsed(actual, summary, version, schema, properties, chunks, ordered, firstOrdinary,
                globalAlignmentShift, preambleSize);
    }

    public static boolean looksLikeMxc(byte[] bytes, int length) {
        byte[] magic = AssetContainerConstant.magic();
        if (length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) if (bytes[i] != magic[i]) return false;
        return true;
    }

    private static String decodeUtf8(byte[] source, int offset, int length, String what, DecodePolicy policy,
                                     CancellationToken token) throws IOException {
        if (length > policy.maxStringBytes()) throw new MxcFormatException(MxcFormatException.Reason.LIMIT,
                what + " exceeds string limit");
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(source, offset, length)).toString();
        } catch (CharacterCodingException invalid) {
            throw malformed("Invalid UTF-8 in " + what);
        }
    }

    private static ShortString shortString(byte[] source, int cursor, int limit, DecodePolicy policy,
                                           CancellationToken token) throws IOException {
        if (cursor >= limit) throw malformed("Truncated short ASCII string");
        int length = source[cursor++] & 255;
        if (cursor > limit - length) throw malformed("Short ASCII string overruns its field boundary");
        if (length > policy.maxStringBytes()) throw new MxcFormatException(MxcFormatException.Reason.LIMIT,
                "Short ASCII string exceeds string limit");
        for (int i = 0; i < length; i++) {
            int value = source[cursor + i] & 255;
            if (value == 0 || value > 127) throw malformed("Short string is not strict non-NUL ASCII");
        }
        token.check();
        return new ShortString(new String(source, cursor, length, StandardCharsets.US_ASCII), cursor + length);
    }

    private static String fixedString(byte[] source, int offset, int width, String what) throws IOException {
        int length = 0;
        while (length < width && source[offset + length] != 0) {
            int value = source[offset + length] & 255;
            if (value == 0 || value > 127) throw malformed("Fixed string contains non-ASCII bytes: " + what);
            length++;
        }
        for (int i = length; i < width; i++) if (source[offset + i] != 0) throw malformed("Non-zero fixed padding: " + what);
        return new String(source, offset, length, StandardCharsets.US_ASCII);
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | (bytes[offset + 1] & 255) << 8;
    }
    private static int signedU16(byte[] bytes, int offset) { return (short) u16(bytes, offset); }
    private static int i32(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | (bytes[offset + 1] & 255) << 8
                | (bytes[offset + 2] & 255) << 16 | (bytes[offset + 3] & 255) << 24;
    }
    private static MxcFormatException malformed(String message) {
        return new MxcFormatException(MxcFormatException.Reason.MALFORMED, message);
    }

    private record ShortString(String value, int next) {}
    private record Parsed(byte[] containerId, String summary, ContainerVersion version, String schema,
                          Map<Integer, String> properties, Map<String, ChunkInfo> chunks,
                          java.util.List<ChunkInfo> ordered, String firstOrdinary, int alignmentShift,
                          int preambleSize) {}
}
