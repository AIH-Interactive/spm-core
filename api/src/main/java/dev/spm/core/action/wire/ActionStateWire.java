package dev.spm.core.action.wire;

import dev.spm.core.api.action.ActionCatalog;
import dev.spm.core.api.action.ActionDescriptor;
import dev.spm.core.api.action.ActionId;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Compact big-endian wire codec for action state synchronization and append-only ordinal
 * compatibility verification.
 *
 * <p>Three fixed-size layouts are supported:
 * <ul>
 *   <li><strong>Core wire ({@value #CORE_WIRE_BYTES} bytes)</strong>:
 *       {@code {short actionOrdinal, byte flags, int startStep}}</li>
 *   <li><strong>Player frame ({@value #PLAYER_FRAME_BYTES} bytes)</strong>:
 *       {@code {int playerId, short actionOrdinal, byte flags, int startStep}}</li>
 *   <li><strong>Tagged frame ({@value #TAGGED_FRAME_BYTES} bytes)</strong>:
 *       {@code {int magic (0x53504D41 'SPMA'), byte version (1), int playerId, short actionOrdinal, byte flags, int startStep}}</li>
 * </ul>
 *
 * <p>Network synchronization is intentionally deferred beyond 2.4.0-b4, while the wire format and
 * append-only ordinal rule are locked in 1.3.8 so future releases never renumber existing IDs.
 */
public final class ActionStateWire {
    /** Byte size of the core payload: {@code short actionOrdinal + byte flags + int startStep}. */
    public static final int CORE_WIRE_BYTES = 7;
    /** Byte size of a player-addressed frame: {@code int playerId + 7-byte core}. */
    public static final int PLAYER_FRAME_BYTES = 11;
    /** Byte size of a versioned, magic-prefixed player frame. */
    public static final int TAGGED_FRAME_BYTES = 16;

    /** Magic header ({@code "SPMA"}) for tagged frames. */
    public static final int TAGGED_MAGIC = 0x53504D41;
    /** Current wire version byte for tagged frames. */
    public static final byte WIRE_VERSION = 1;

    /** Flag bit indicating the action is currently active (not cleared). */
    public static final byte FLAG_ACTIVE = 1;
    /** Flag bit indicating first-person perspective. */
    public static final byte FLAG_FIRST_PERSON = 1 << 1;
    /** Flag bit indicating looping playback. */
    public static final byte FLAG_LOOPING = 1 << 2;
    /** Flag bit indicating additive composition. */
    public static final byte FLAG_ADDITIVE = 1 << 3;

    private ActionStateWire() {
    }

    /**
     * Compact 7-byte action state payload.
     *
     * @param actionOrdinal non-negative canonical ordinal from {@link ActionCatalog}
     * @param flags bitmask of {@code FLAG_*} bits
     * @param startStep fixed-step clock tick when the action began
     */
    public record CoreState(short actionOrdinal, byte flags, int startStep) {
        /** Validates that {@code actionOrdinal} is non-negative. */
        public CoreState {
            if (actionOrdinal < 0) {
                throw new IllegalArgumentException("actionOrdinal must be non-negative: " + actionOrdinal);
            }
        }

        /**
         * Creates a core state from an int ordinal, checking range {@code 0..Short.MAX_VALUE}.
         *
         * @param ordinal canonical ordinal
         * @param flags flag bits
         * @param startStep start step
         * @return the core state
         */
        public static CoreState of(int ordinal, byte flags, int startStep) {
            if (ordinal < 0 || ordinal > ActionDescriptor.MAX_ORDINAL) {
                throw new IllegalArgumentException("ordinal out of wire short range: " + ordinal);
            }
            return new CoreState((short) ordinal, flags, startStep);
        }

        /** @return {@code true} if {@link #FLAG_ACTIVE} is set */
        public boolean isActive() {
            return (flags & FLAG_ACTIVE) != 0;
        }

        /** @return {@code true} if {@link #FLAG_FIRST_PERSON} is set */
        public boolean isFirstPerson() {
            return (flags & FLAG_FIRST_PERSON) != 0;
        }
    }

    /**
     * Player-addressed wire frame combining {@code playerId} with {@link CoreState}.
     *
     * @param playerId host-assigned numeric player identifier
     * @param actionOrdinal non-negative canonical ordinal
     * @param flags bitmask of {@code FLAG_*} bits
     * @param startStep fixed-step clock tick when the action began
     */
    public record PlayerFrame(int playerId, short actionOrdinal, byte flags, int startStep) {
        /** Validates that {@code actionOrdinal} is non-negative. */
        public PlayerFrame {
            if (actionOrdinal < 0) {
                throw new IllegalArgumentException("actionOrdinal must be non-negative: " + actionOrdinal);
            }
        }

        /**
         * Creates a player frame from an int ordinal.
         *
         * @param playerId player identifier
         * @param ordinal canonical ordinal
         * @param flags flag bits
         * @param startStep start step
         * @return the frame
         */
        public static PlayerFrame of(int playerId, int ordinal, byte flags, int startStep) {
            if (ordinal < 0 || ordinal > ActionDescriptor.MAX_ORDINAL) {
                throw new IllegalArgumentException("ordinal out of wire short range: " + ordinal);
            }
            return new PlayerFrame(playerId, (short) ordinal, flags, startStep);
        }

        /**
         * Extracts the 7-byte {@link CoreState}.
         *
         * @return core state without {@code playerId}
         */
        public CoreState toCoreState() {
            return new CoreState(actionOrdinal, flags, startStep);
        }
    }

    // ---- 7-byte core wire ----------------------------------------------------------------

    /**
     * Encodes a 7-byte core wire payload.
     *
     * @param state the state to encode
     * @return a fresh 7-byte array
     */
    public static byte[] encodeCore(CoreState state) {
        byte[] out = new byte[CORE_WIRE_BYTES];
        encodeCore(state, out, 0);
        return out;
    }

    /**
     * Encodes a 7-byte core wire payload into {@code dst} starting at {@code offset}.
     *
     * @param state the state to encode
     * @param dst destination buffer
     * @param offset starting byte index
     */
    public static void encodeCore(CoreState state, byte[] dst, int offset) {
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
        checkBounds(dst, offset, CORE_WIRE_BYTES);
        writeShort(dst, offset, state.actionOrdinal());
        dst[offset + 2] = state.flags();
        writeInt(dst, offset + 3, state.startStep());
    }

    /**
     * Encodes a 7-byte core wire payload into a {@link ByteBuffer} in big-endian order.
     *
     * @param state the state to encode
     * @param buffer destination buffer with at least {@value #CORE_WIRE_BYTES} bytes remaining
     */
    public static void encodeCore(CoreState state, ByteBuffer buffer) {
        if (state == null || buffer == null) {
            throw new IllegalArgumentException("state and buffer must not be null");
        }
        if (buffer.remaining() < CORE_WIRE_BYTES) {
            throw new IllegalArgumentException("buffer needs at least " + CORE_WIRE_BYTES + " remaining bytes");
        }
        ByteOrder previous = buffer.order();
        try {
            buffer.order(ByteOrder.BIG_ENDIAN);
            buffer.putShort(state.actionOrdinal());
            buffer.put(state.flags());
            buffer.putInt(state.startStep());
        } finally {
            buffer.order(previous);
        }
    }

    /**
     * Decodes a 7-byte core wire payload from the start of {@code src}.
     *
     * @param src source bytes (must have length at least {@value #CORE_WIRE_BYTES})
     * @return decoded state
     */
    public static CoreState decodeCore(byte[] src) {
        return decodeCore(src, 0);
    }

    /**
     * Decodes a 7-byte core wire payload from {@code src} at {@code offset}.
     *
     * @param src source bytes
     * @param offset starting byte index
     * @return decoded state
     */
    public static CoreState decodeCore(byte[] src, int offset) {
        checkBounds(src, offset, CORE_WIRE_BYTES);
        short ordinal = readShort(src, offset);
        byte flags = src[offset + 2];
        int startStep = readInt(src, offset + 3);
        return new CoreState(ordinal, flags, startStep);
    }

    /**
     * Decodes a 7-byte core wire payload from a {@link ByteBuffer} in big-endian order.
     *
     * @param buffer source buffer with at least {@value #CORE_WIRE_BYTES} bytes remaining
     * @return decoded state
     */
    public static CoreState decodeCore(ByteBuffer buffer) {
        if (buffer == null || buffer.remaining() < CORE_WIRE_BYTES) {
            throw new IllegalArgumentException("buffer needs at least " + CORE_WIRE_BYTES + " remaining bytes");
        }
        ByteOrder previous = buffer.order();
        try {
            buffer.order(ByteOrder.BIG_ENDIAN);
            short ordinal = buffer.getShort();
            byte flags = buffer.get();
            int startStep = buffer.getInt();
            return new CoreState(ordinal, flags, startStep);
        } finally {
            buffer.order(previous);
        }
    }

    // ---- 11-byte player frame ------------------------------------------------------------

    /**
     * Encodes an 11-byte player frame.
     *
     * @param frame the frame to encode
     * @return a fresh 11-byte array
     */
    public static byte[] encodePlayerFrame(PlayerFrame frame) {
        byte[] out = new byte[PLAYER_FRAME_BYTES];
        encodePlayerFrame(frame, out, 0);
        return out;
    }

    /**
     * Encodes an 11-byte player frame into {@code dst} at {@code offset}.
     *
     * @param frame the frame to encode
     * @param dst destination buffer
     * @param offset starting byte index
     */
    public static void encodePlayerFrame(PlayerFrame frame, byte[] dst, int offset) {
        if (frame == null) {
            throw new IllegalArgumentException("frame must not be null");
        }
        checkBounds(dst, offset, PLAYER_FRAME_BYTES);
        writeInt(dst, offset, frame.playerId());
        writeShort(dst, offset + 4, frame.actionOrdinal());
        dst[offset + 6] = frame.flags();
        writeInt(dst, offset + 7, frame.startStep());
    }

    /**
     * Decodes an 11-byte player frame from {@code src}.
     *
     * @param src source bytes
     * @return decoded frame
     */
    public static PlayerFrame decodePlayerFrame(byte[] src) {
        return decodePlayerFrame(src, 0);
    }

    /**
     * Decodes an 11-byte player frame from {@code src} at {@code offset}.
     *
     * @param src source bytes
     * @param offset starting byte index
     * @return decoded frame
     */
    public static PlayerFrame decodePlayerFrame(byte[] src, int offset) {
        checkBounds(src, offset, PLAYER_FRAME_BYTES);
        int playerId = readInt(src, offset);
        short ordinal = readShort(src, offset + 4);
        byte flags = src[offset + 6];
        int startStep = readInt(src, offset + 7);
        return new PlayerFrame(playerId, ordinal, flags, startStep);
    }

    // ---- 16-byte tagged frame ------------------------------------------------------------

    /**
     * Encodes a 16-byte versioned tagged frame with magic {@value #TAGGED_MAGIC} and version
     * {@value #WIRE_VERSION}.
     *
     * @param frame the frame to encode
     * @return a fresh 16-byte array
     */
    public static byte[] encodeTaggedFrame(PlayerFrame frame) {
        byte[] out = new byte[TAGGED_FRAME_BYTES];
        encodeTaggedFrame(frame, out, 0);
        return out;
    }

    /**
     * Encodes a 16-byte versioned tagged frame into {@code dst} at {@code offset}.
     *
     * @param frame the frame to encode
     * @param dst destination buffer
     * @param offset starting byte index
     */
    public static void encodeTaggedFrame(PlayerFrame frame, byte[] dst, int offset) {
        if (frame == null) {
            throw new IllegalArgumentException("frame must not be null");
        }
        checkBounds(dst, offset, TAGGED_FRAME_BYTES);
        writeInt(dst, offset, TAGGED_MAGIC);
        dst[offset + 4] = WIRE_VERSION;
        encodePlayerFrame(frame, dst, offset + 5);
    }

    /**
     * Decodes and validates a 16-byte tagged frame from {@code src}.
     *
     * @param src source bytes
     * @return decoded frame
     * @throws IllegalArgumentException if magic or wire version does not match
     */
    public static PlayerFrame decodeTaggedFrame(byte[] src) {
        return decodeTaggedFrame(src, 0);
    }

    /**
     * Decodes and validates a 16-byte tagged frame from {@code src} at {@code offset}.
     *
     * @param src source bytes
     * @param offset starting byte index
     * @return decoded frame
     * @throws IllegalArgumentException if magic or wire version does not match
     */
    public static PlayerFrame decodeTaggedFrame(byte[] src, int offset) {
        checkBounds(src, offset, TAGGED_FRAME_BYTES);
        int magic = readInt(src, offset);
        if (magic != TAGGED_MAGIC) {
            throw new IllegalArgumentException("invalid ActionStateWire magic: 0x" + Integer.toHexString(magic));
        }
        byte version = src[offset + 4];
        if (version != WIRE_VERSION) {
            throw new IllegalArgumentException("unsupported ActionStateWire version: " + (version & 0xFF));
        }
        return decodePlayerFrame(src, offset + 5);
    }

    // ---- append-only ordinal stability ---------------------------------------------------

    /**
     * Verifies that {@code candidate} is a strict append-only evolution of {@code baselineKeys}:
     * every baseline ordinal keeps its exact key at the same index, and new actions may only be
     * appended after the baseline prefix.
     *
     * @param baselineKeys ordered action key list from the baseline release
     * @param candidate the candidate catalog to validate
     * @throws IllegalStateException if any baseline action was removed, renamed or reordered
     */
    public static void validateAppendOnly(List<String> baselineKeys, ActionCatalog candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("candidate catalog must not be null");
        }
        validateAppendOnly(baselineKeys, candidate.idKeys());
    }

    /**
     * Verifies that {@code candidateKeys} is a strict append-only evolution of {@code baselineKeys}.
     *
     * @param baselineKeys ordered action key list from the baseline release
     * @param candidateKeys ordered action key list to validate
     * @throws IllegalStateException if any baseline action was removed, renamed or reordered, or
     *     if {@code candidateKeys} contains invalid or duplicate keys
     */
    public static void validateAppendOnly(List<String> baselineKeys, List<String> candidateKeys) {
        if (baselineKeys == null || candidateKeys == null) {
            throw new IllegalArgumentException("baselineKeys and candidateKeys must not be null");
        }
        if (candidateKeys.size() > ActionDescriptor.MAX_ORDINAL + 1) {
            throw new IllegalStateException("candidate catalog exceeds maximum wire ordinal count");
        }
        Set<String> unique = new HashSet<>(candidateKeys.size());
        for (int i = 0; i < candidateKeys.size(); i++) {
            String key = candidateKeys.get(i);
            if (!ActionId.isValidKey(key)) {
                throw new IllegalStateException("invalid action key at ordinal " + i + ": '" + key + "'");
            }
            if (!unique.add(key)) {
                throw new IllegalStateException("duplicate action key at ordinal " + i + ": '" + key + "'");
            }
        }
        if (candidateKeys.size() < baselineKeys.size()) {
            throw new IllegalStateException("catalog shrank from " + baselineKeys.size()
                    + " to " + candidateKeys.size() + " actions (append-only invariant violated)");
        }
        for (int i = 0; i < baselineKeys.size(); i++) {
            String expected = baselineKeys.get(i);
            String actual = candidateKeys.get(i);
            if (!expected.equals(actual)) {
                throw new IllegalStateException("ordinal " + i + " changed from '" + expected
                        + "' to '" + actual + "' (ordinals are append-only and never reordered)");
            }
        }
    }

    // ---- binary primitives ---------------------------------------------------------------

    private static void checkBounds(byte[] buf, int offset, int length) {
        if (buf == null) {
            throw new IllegalArgumentException("buffer must not be null");
        }
        if (offset < 0 || length < 0 || offset > buf.length - length) {
            throw new IllegalArgumentException("buffer slice [" + offset + ".." + (offset + length)
                    + ") out of bounds for length " + buf.length);
        }
    }

    private static void writeShort(byte[] dst, int offset, short value) {
        dst[offset] = (byte) (value >>> 8);
        dst[offset + 1] = (byte) value;
    }

    private static short readShort(byte[] src, int offset) {
        return (short) (((src[offset] & 0xFF) << 8) | (src[offset + 1] & 0xFF));
    }

    private static void writeInt(byte[] dst, int offset, int value) {
        dst[offset] = (byte) (value >>> 24);
        dst[offset + 1] = (byte) (value >>> 16);
        dst[offset + 2] = (byte) (value >>> 8);
        dst[offset + 3] = (byte) value;
    }

    private static int readInt(byte[] src, int offset) {
        return ((src[offset] & 0xFF) << 24)
                | ((src[offset + 1] & 0xFF) << 16)
                | ((src[offset + 2] & 0xFF) << 8)
                | (src[offset + 3] & 0xFF);
    }
}
