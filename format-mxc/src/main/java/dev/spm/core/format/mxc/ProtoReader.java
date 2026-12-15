package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodeLimitException;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ImportErrorCode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Minimal bounded proto3 wire reader: varint, fixed32/64, length-delimited and packed scalars. */
final class ProtoReader {
    @FunctionalInterface interface LongSink { void accept(long value) throws IOException; }
    @FunctionalInterface interface FloatSink { void accept(float value) throws IOException; }

    private final byte[] data;
    private int position;
    private final int end;
    private final int depth;
    final ProtoScope scope;
    private int fieldNumber;
    private int wireType;

    ProtoReader(byte[] data, int offset, int length, int depth, ProtoScope scope) throws IOException {
        this.data = data;
        this.position = offset;
        this.end = offset + length;
        this.depth = depth;
        this.scope = scope;
        if (depth > scope.policy.maxDepth()) throw new DecodeLimitException(ImportErrorCode.DEPTH_LIMIT,
                "mxc protobuf nesting limit");
    }

    boolean next() throws IOException {
        if (position == end) return false;
        scope.token.check();
        long tag = varint();
        if (tag <= 0 || tag > 0xFFFFFFFFL) throw malformed("Invalid protobuf tag");
        fieldNumber = (int) (tag >>> 3);
        wireType = (int) (tag & 7);
        if (fieldNumber == 0 || wireType == 4 || wireType == 6 || wireType == 7) throw malformed("Invalid protobuf field/wire type");
        return true;
    }

    int field() { return fieldNumber; }
    int wire() { return wireType; }
    boolean atEnd() { return position == end; }

    long varint() throws IOException {
        long result = 0;
        for (int index = 0; index < 10; index++) {
            if (position >= end) throw malformed("Truncated protobuf varint");
            int value = data[position++] & 255;
            if (index == 9 && value > 1) throw malformed("Protobuf varint exceeds 64 bits");
            result |= (long) (value & 127) << (index * 7);
            if ((value & 128) == 0) return result;
        }
        throw malformed("Protobuf varint is longer than 10 bytes");
    }

    int fixed32() throws IOException {
        if (position > end - 4) throw malformed("Truncated protobuf fixed32");
        int value = (data[position] & 255) | (data[position + 1] & 255) << 8
                | (data[position + 2] & 255) << 16 | (data[position + 3] & 255) << 24;
        position += 4;
        return value;
    }

    long fixed64() throws IOException {
        if (position > end - 8) throw malformed("Truncated protobuf fixed64");
        long low = fixed32() & 0xFFFFFFFFL;
        long high = fixed32() & 0xFFFFFFFFL;
        return low | high << 32;
    }

    private int length() throws IOException {
        long length = varint();
        if (length < 0 || length > Integer.MAX_VALUE || length > end - position) {
            throw malformed("Protobuf length-delimited field overruns its parent");
        }
        return (int) length;
    }

    byte[] bytes() throws IOException {
        int length = length();
        if (length > scope.policy.maxStringBytes()) throw new DecodeLimitException(ImportErrorCode.STRING_LIMIT,
                "mxc protobuf bytes/string limit");
        byte[] value = java.util.Arrays.copyOfRange(data, position, position + length);
        position += length;
        return value;
    }

    String string() throws IOException {
        int length = length();
        if (length > scope.policy.maxStringBytes()) throw new DecodeLimitException(ImportErrorCode.STRING_LIMIT,
                "mxc protobuf string limit");
        try {
            String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, position, length)).toString();
            position += length;
            return value;
        } catch (CharacterCodingException invalid) {
            throw malformed("Invalid UTF-8 protobuf string");
        }
    }

    ProtoReader message() throws IOException {
        int length = length();
        ProtoReader child = new ProtoReader(data, position, length, depth + 1, scope);
        position += length;
        return child;
    }

    void repeatedVarints(int wire, LongSink sink) throws IOException {
        if (wire == 0) {
            scope.item();
            sink.accept(varint());
        } else if (wire == 2) {
            int length = length();
            int limit = position + length;
            while (position < limit) {
                scope.item();
                long value = varint();
                if (position > limit) throw malformed("Packed varint crosses field boundary");
                sink.accept(value);
            }
            if (position != limit) throw malformed("Packed varint length mismatch");
        } else {
            throw malformed("Unexpected wire type for repeated varint");
        }
    }

    void repeatedFloats(int wire, FloatSink sink) throws IOException {
        if (wire == 5) {
            scope.item();
            sink.accept(Float.intBitsToFloat(fixed32()));
        } else if (wire == 2) {
            int length = length();
            if ((length & 3) != 0) throw malformed("Packed float payload is not 4-byte aligned");
            int limit = position + length;
            while (position < limit) {
                scope.item();
                sink.accept(Float.intBitsToFloat(fixed32()));
            }
        } else {
            throw malformed("Unexpected wire type for repeated float");
        }
    }

    void skipUnknown(int wire) throws IOException {
        switch (wire) {
            case 0 -> varint();
            case 1 -> fixed64();
            case 2 -> {
                int length = length();
                if (length > scope.policy.maxStringBytes()) throw new DecodeLimitException(ImportErrorCode.STRING_LIMIT,
                        "Unknown protobuf field exceeds byte limit");
                position += length;
            }
            case 5 -> fixed32();
            case 3 -> skipGroup();
            default -> throw malformed("Unsupported protobuf wire type");
        }
    }

    private void skipGroup() throws IOException {
        if (depth + 1 > scope.policy.maxDepth()) throw new DecodeLimitException(ImportErrorCode.DEPTH_LIMIT,
                "Unknown protobuf group nesting limit");
        int owner = fieldNumber;
        while (true) {
            if (position == end) throw malformed("Unterminated deprecated protobuf group");
            long tag = varint();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (wire == 4) {
                if (field != owner) throw malformed("Mismatched protobuf end-group tag");
                return;
            }
            fieldNumber = field;
            skipUnknown(wire);
        }
    }

    private static MxcFormatException malformed(String message) {
        return new MxcFormatException(MxcFormatException.Reason.MALFORMED, message);
    }

    /** Per-decode accounting shared by every nested message reader. */
    static final class ProtoScope {
        final DecodePolicy policy;
        final CancellationToken token;
        private long objects;

        ProtoScope(DecodePolicy policy, CancellationToken token) {
            this.policy = policy;
            this.token = token;
        }

        void object() throws IOException {
            if (++objects > policy.maxObjects()) throw new DecodeLimitException(ImportErrorCode.OBJECT_LIMIT,
                    "mxc protobuf object limit");
        }

        void collection(long size) throws IOException {
            if (size < 0 || size > policy.maxCollectionEntries()) throw new DecodeLimitException(
                    ImportErrorCode.COLLECTION_LIMIT, "mxc protobuf collection limit");
        }

        void item() throws IOException {
            token.check();
        }
    }
}
