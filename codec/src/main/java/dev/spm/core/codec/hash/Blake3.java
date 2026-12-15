package dev.spm.core.codec.hash;

import java.util.Objects;
import java.util.Arrays;

/**
 * Pure-Java BLAKE3 in the default, unkeyed 256-bit hash mode.
 *
 * <p>This is an independent implementation of the public BLAKE3 specification: 64-byte blocks,
 * 1024-byte chunks and a binary Merkle tree whose left subtrees contain the largest power of two
 * number of chunks smaller than the whole. No native library, keyed mode or extra domain separator
 * is used.
 */
public final class Blake3 {
    public static final int HASH_SIZE = 32;
    private static final int BLOCK_LEN = 64;
    private static final int CHUNK_LEN = 1024;
    private static final int[] IV = {
            0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
            0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19};
    private static final int CHUNK_START = 1;
    private static final int CHUNK_END = 2;
    private static final int PARENT = 4;
    private static final int ROOT = 8;
    private static final int[] PERMUTATION = {2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8};

    private Blake3() {}

    /** Returns the default 32-byte BLAKE3 digest of {@code input}. */
    public static byte[] hash(byte[] input) {
        Objects.requireNonNull(input, "input");
        return hash(input, 0, input.length);
    }

    /** Returns the default 32-byte BLAKE3 digest of a byte range. */
    public static byte[] hash(byte[] input, int offset, int length) {
        Objects.requireNonNull(input, "input");
        Objects.checkFromIndexSize(offset, length, input.length);
        return rootOutput(input, offset, length);
    }

    /** Returns the default digest as 64 lowercase hexadecimal characters. */
    public static String hashHex(byte[] input) {
        byte[] digest = hash(input);
        char[] text = new char[digest.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < digest.length; i++) {
            text[i * 2] = digits[(digest[i] >>> 4) & 15];
            text[i * 2 + 1] = digits[digest[i] & 15];
        }
        return new String(text);
    }

    /** Stream arbitrary-size input using a stack of complete subtree chaining values; constant heap. */
    public static Hasher newHasher() { return new Hasher(); }

    public static final class Hasher {
        private final long[][] stack = new long[54][8];
        private final int[] state = IV.clone();
        private final int[] block = new int[16];
        private byte[] pending = new byte[128];
        private long chunks, position;
        private int stackDepth, blockLength, pendingBlockLength = 128, flags = CHUNK_START;

        private Hasher() {}

        public Hasher update(byte[] input) { return update(input, 0, input.length); }

        public Hasher update(byte[] input, int offset, int length) {
            Objects.checkFromIndexSize(offset, length, input.length);
            if (length == 0) return this;
            int cursor = 0;
            while (cursor < length) {
                int take = (int) Math.min(length - cursor, (position < 64 ? 64 : 128) - position);
                System.arraycopy(input, offset + cursor, pending, blockLength, take);
                cursor += take; blockLength += take; position += take;
                if (blockLength == pendingBlockLength) {
                    for (int j = 0; j < 16; j++) {
                        int at = j * 4;
                        block[j] = (pending[at] & 255) | (pending[at + 1] & 255) << 8
                                | (pending[at + 2] & 255) << 16 | (pending[at + 3] & 255) << 24;
                    }
                    boolean chunkEnd = blockLength == 1024;
                    flags |= chunkEnd ? CHUNK_END : 0;
                    int[] cv = compress(state, block, chunks, pendingBlockLength, flags);
                    Arrays.fill(state, 0); Arrays.fill(pending, (byte) 0); Arrays.fill(block, 0);
                    if (chunkEnd) {
                        add(cv);
                        System.arraycopy(IV, 0, state, 0, 8);
                        position = 0; blockLength = 0; flags = CHUNK_START;
                    } else {
                        System.arraycopy(cv, 0, state, 0, 8);
                        blockLength = 0; pendingBlockLength = pending.length; position = 64; flags = 0;
                    }
                }
            }
            return this;
        }

        private void add(int[] cv) {
            chunks -= 1;
            long total = chunks;
            for (int i = 0; i < 8; i++) stack[stackDepth][i] = cv[i] & 0xFFFFFFFFL;
            stackDepth++;
            while ((total & 1) == 0) {
                int[] parent = parent(stack[stackDepth - 2], stack[stackDepth - 1]);
                stackDepth--;
                for (int i = 0; i < 8; i++) stack[stackDepth - 1][i] = parent[i] & 0xFFFFFFFFL;
                total >>>= 1;
            }
            chunks++;
        }

        private static int[] parent(long[] left, long[] right) {
            int[] block = new int[16];
            for (int i = 0; i < 8; i++) { block[i] = (int) left[i]; block[i + 8] = (int) right[i]; }
            return compress(IV, block, 0, BLOCK_LEN, PARENT);
        }

        public byte[] digest() {
            int[] words = block.clone();
            for (int i = 0; i < blockLength; i++) {
                words[(i >>> 2) & 15] |= (pending[i] & 255) << ((i & 3) << 3);
            }
            int[] cv = state, root;
            long counter = chunks;
            int lastFlags = flags | CHUNK_END, lastLength = blockLength;
            if (stackDepth > 0 && blockLength == 0) {
                // Completed power-of-two chunk count: merge pending left subtrees with the new empty chunk.
                cv = Arrays.copyOf(IV, 8); words = new int[16]; counter = 0;
                lastLength = 0;
                lastFlags = CHUNK_START | CHUNK_END;
                root = compress(cv, words, 0, 0, lastFlags | ROOT);
                for (int i = 0; i < 8; i++) cv[i] = root[i];
                for (int depth = stackDepth - 1; depth >= 0; depth--) {
                    int[] parentBlock = new int[16];
                    for (int i = 0; i < 8; i++) {
                        parentBlock[i] = (int) stack[depth][i]; parentBlock[i + 8] = cv[i];
                    }
                    root = compress(IV, parentBlock, 0, BLOCK_LEN, PARENT | ROOT);
                    for (int i = 0; i < 8; i++) cv[i] = root[i];
                }
                return wordsToBytes(root, 0, HASH_SIZE);
            }
            root = compress(cv, words, counter, lastLength, lastFlags | ROOT);
            return wordsToBytes(root, 0, HASH_SIZE);
        }
    }

    private static byte[] rootOutput(byte[] input, int offset, int length) {
        return newHasher().update(input, offset, length).digest();
    }

    private static int[] words(byte[] input, int offset, int length) {
        int[] words = new int[16];
        for (int i = 0; i < length; i++) {
            words[i >>> 2] |= (input[offset + i] & 255) << ((i & 3) << 3);
        }
        return words;
    }

    private static int[] compressWords(int[] cv, int[] blockWords, long counter, int blockLength, int flags) {
        return compress(cv, blockWords, counter, blockLength, flags);
    }

    private static int[] compress(int[] cv, int[] blockWords, long counter, int blockLength, int flags) {
        int[] state = new int[16];
        System.arraycopy(cv, 0, state, 0, 8);
        System.arraycopy(IV, 0, state, 8, 4);
        state[12] = (int) counter;
        state[13] = (int) (counter >>> 32);
        state[14] = blockLength;
        state[15] = flags;
        int[] m = blockWords.clone();
        for (int round = 0; round < 7; round++) {
            mix(state, m);
            if (round != 6) {
                int[] permuted = new int[16];
                for (int i = 0; i < 16; i++) permuted[i] = m[PERMUTATION[i]];
                m = permuted;
            }
        }
        for (int i = 0; i < 8; i++) {
            state[i] = state[i] ^ state[i + 8];
            state[i + 8] = state[i + 8] ^ cv[i];
        }
        return state;
    }

    private static int[] compress(long[] cv, int[] m, long counter, int blockLength, int flags) {
        int[] c = new int[8];
        for (int i = 0; i < 8; i++) c[i] = (int) cv[i];
        return compress(c, m, counter, blockLength, flags);
    }

    private static void mix(int[] s, int[] m) {
        g(s, 0, 4, 8, 12, m[0], m[1]);
        g(s, 1, 5, 9, 13, m[2], m[3]);
        g(s, 2, 6, 10, 14, m[4], m[5]);
        g(s, 3, 7, 11, 15, m[6], m[7]);
        g(s, 0, 5, 10, 15, m[8], m[9]);
        g(s, 1, 6, 11, 12, m[10], m[11]);
        g(s, 2, 7, 8, 13, m[12], m[13]);
        g(s, 3, 4, 9, 14, m[14], m[15]);
    }

    private static void g(int[] s, int a, int b, int c, int d, int mx, int my) {
        s[a] = s[a] + s[b] + mx;
        s[d] = Integer.rotateRight(s[d] ^ s[a], 16);
        s[c] = s[c] + s[d];
        s[b] = Integer.rotateRight(s[b] ^ s[c], 12);
        s[a] = s[a] + s[b] + my;
        s[d] = Integer.rotateRight(s[d] ^ s[a], 8);
        s[c] = s[c] + s[d];
        s[b] = Integer.rotateRight(s[b] ^ s[c], 7);
    }

    private static byte[] wordsToBytes(int[] words, int wordOffset, int byteLength) {
        byte[] output = new byte[byteLength];
        for (int i = 0; i < byteLength; i++) {
            output[i] = (byte) (words[wordOffset + (i >>> 2)] >>> ((i & 3) << 3));
        }
        return output;
    }
}
