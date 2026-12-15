package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodeLimitException;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ImportErrorCode;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Bounded proto3 wire reader. Each known field consumes its full value before the next tag. */
final class ProtoReader {
    @FunctionalInterface interface LongSink { void accept(long value) throws IOException; }
    @FunctionalInterface interface FloatSink { void accept(float value) throws IOException; }

    private final byte[] data;
    private int position;
    private final int end;
    private final int depth;
    final ProtoScope scope;
    private int fieldNumber, wireType;
    private boolean valueConsumed;

    ProtoReader(byte[] data, int offset, int length, int depth, ProtoScope scope) throws IOException {
        this.data = data; this.position = offset; this.end = offset + length; this.depth = depth; this.scope = scope;
        if (depth > scope.policy.maxDepth()) throw new DecodeLimitException(ImportErrorCode.DEPTH_LIMIT, "mxc protobuf nesting limit");
    }

    boolean next() throws IOException {
        valueConsumed = true;
        if (position >= end) return false;
        scope.token.check();
        long tag = tagVarint();
        if (tag <= 0 || tag > 0xFFFFFFFFL) throw malformed("Invalid protobuf tag " + tag + " @" + position);
        int rawTag = (int)tag;
        int number = rawTag >>> 3;
        wireType = rawTag & 7;
        if (number <= 0 || wireType == 4 || wireType == 6 || wireType == 7) {
            throw malformed("Invalid protobuf field/wire type " + number + "/" + wireType);
        }
        fieldNumber = number;
        valueConsumed = false;
        return true;
    }
    int field() { return fieldNumber; }
    int wire() { return wireType; }
    boolean atEnd() { return position == end && valueConsumed; }
    /** Known fields reject the wrong wire type. Unknown values use skipUnknown for forward compatibility. */
    void rejectKnownWire() throws IOException { throw malformed("Wrong protobuf wire type for field " + fieldNumber); }
    void skipUnknown(int wire) throws IOException {
        if (wire != wireType) throw new IllegalArgumentException("Wire type does not belong to current field");
        switch (wire) {
            case 0 -> varint();
            case 1 -> fixed64();
            case 2 -> { int length = length(); position += length; }
            case 3 -> skipGroup(depth + 1);
            case 5 -> fixed32();
            default -> throw malformed("Unsupported protobuf wire type");
        }
        valueConsumed = true;
    }
    private void skipGroup(int groupDepth) throws IOException {
        if (groupDepth > scope.policy.maxDepth()) throw new DecodeLimitException(ImportErrorCode.DEPTH_LIMIT, "Unknown group nesting limit");
        int owner = fieldNumber;
        while (position < end) {
            long tag = tagVarint();
            if (tag <= 0 || tag > 0xFFFFFFFFL) throw malformed("Invalid group tag");
            int field = (int)(tag >>> 3), wire = (int)(tag & 7);
            if (wire == 4) { if (field != owner) throw malformed("Mismatched group end"); return; }
            if (field == 0 || wire == 6 || wire == 7) throw malformed("Invalid group field");
            fieldNumber = field; wireType = wire;
            if (wire == 3) skipGroup(groupDepth + 1); else skipUnknown(wire);
        }
        throw malformed("Unterminated deprecated protobuf group");
    }
    private long tagVarint() throws IOException {
        long tag = varint();
        if (tag <= 0 || tag > 0xFFFFFFFFL) throw malformed("Invalid protobuf tag");
        return tag;
    }
    long varint() throws IOException {
        long result = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (position == end) throw malformed("Truncated protobuf varint");
            int value = data[position++] & 255;
            if (shift == 63 && value > 1) throw malformed("Protobuf varint exceeds 64 bits");
            result |= (long)(value & 127) << shift;
            if ((value & 128) == 0) { valueConsumed = true; return result; }
        }
        throw malformed("Protobuf varint is too long");
    }
    int fixed32() throws IOException {
        if (position < 0 || position > end || (long) position + 4L > (long) end) throw malformed("Truncated protobuf fixed32");
        long value = data[position] & 255L;
        value |= (data[position + 1] & 255L) << 8;
        value |= (data[position + 2] & 255L) << 16;
        value |= (data[position + 3] & 255L) << 24;
        position += 4; valueConsumed = true;
        return (int)value;
    }
    long fixed64() throws IOException {
        if (position < 0 || position > end || (long) position + 8L > (long) end) throw malformed("Truncated protobuf fixed64");
        long low = Integer.toUnsignedLong(fixed32());
        long high = Integer.toUnsignedLong(fixed32());
        return low | high << 32;
    }
    private int length() throws IOException {
        long n = varint();
        if (n < 0 || n > Integer.MAX_VALUE) throw malformed("Length-delimited field is negative or unrepresentable");
        if ((long) position + n > (long) end) throw malformed("Length-delimited field overruns parent");
        valueConsumed = false;
        return (int)n;
    }
    byte[] bytes() throws IOException {
        int n = length();
        if (n > scope.policy.maxStringBytes()) throw new DecodeLimitException(ImportErrorCode.STRING_LIMIT, "mxc protobuf byte limit");
        byte[] result = java.util.Arrays.copyOfRange(data, position, position + n);
        position += n; valueConsumed = true; return result;
    }
    String string() throws IOException {
        int n = length();
        if (n > scope.policy.maxStringBytes()) throw new DecodeLimitException(ImportErrorCode.STRING_LIMIT, "mxc protobuf string limit");
        try {
            String result = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(data, position, n)).toString();
            position += n; valueConsumed = true; return result;
        } catch (CharacterCodingException failure) { throw malformed("Invalid UTF-8 protobuf string"); }
    }
    ProtoReader message() throws IOException {
        int n = length();
        ProtoReader child = new ProtoReader(data, position, n, depth + 1, scope);
        position += n; valueConsumed = true; return child;
    }
    void repeatedVarints(int wire, LongSink sink) throws IOException {
        if (wire == 0) { scope.item(); sink.accept(varint()); }
        else if (wire == 2) {
            int n = length(), limit = position + n;
            while (position < limit) { scope.item(); long value = varint(); if (position > limit) throw malformed("Packed varint overruns field"); sink.accept(value); }
            valueConsumed = true;
        } else throw malformed("Wrong wire type for repeated varint");
    }
    void repeatedFloats(int wire, FloatSink sink) throws IOException {
        if (wire == 5) { scope.item(); sink.accept(Float.intBitsToFloat(fixed32())); }
        else if (wire == 2) {
            int n = length(); if ((n & 3) != 0) throw malformed("Packed fixed32 is not 4-byte aligned");
            int limit = position + n;
            while (position < limit) { scope.item(); sink.accept(Float.intBitsToFloat(fixed32())); }
            valueConsumed = true;
        } else throw malformed("Wrong wire type for packed float");
    }
    private static MxcFormatException malformed(String message) { return new MxcFormatException(MxcFormatException.Reason.MALFORMED, message); }
    static final class ProtoScope {
        final DecodePolicy policy; final CancellationToken token; private long objects;
        ProtoScope(DecodePolicy policy, CancellationToken token) { this.policy = policy; this.token = token; }
        void object() throws IOException { if (++objects > policy.maxObjects()) throw new DecodeLimitException(ImportErrorCode.OBJECT_LIMIT, "mxc protobuf object limit"); }
        void collection(long size) throws IOException { if (size < 0 || size > policy.maxCollectionEntries()) throw new DecodeLimitException(ImportErrorCode.COLLECTION_LIMIT, "mxc protobuf collection limit"); }
        void item() throws IOException { token.check(); }
    }
}
