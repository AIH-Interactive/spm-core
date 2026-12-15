package dev.spm.core.codec.hash;

import java.util.Objects;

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

    /** Incremental hashing retains only the final chunk and complete left subtrees. */
    static Hasher newHasher() { return new Hasher(); }

    static final class Hasher {
        private final byte[] chunk = new byte[CHUNK_LEN];
        private final java.util.ArrayDeque<int[]> left = new java.util.ArrayDeque<>();
        private int used;
        private long chunks;

        Hasher update(byte[] input, int offset, int length) {
            java.util.Objects.checkFromIndexSize(offset, length, input.length);
            while (length > 0) {
                if (used == CHUNK_LEN) {
                    int[] cv = chunkCv(chunk, 0, used, chunks);
                    for (long count = ++chunks; (count & 1) == 0; count >>>= 1) {
                        cv = parentCv(left.pop(), cv);
                    }
                    left.push(cv);
                    used = 0;
                }
                int n = Math.min(CHUNK_LEN - used, length);
                System.arraycopy(input, offset, chunk, used, n);
                used += n;
                offset += n;
                length -= n;
            }
            return this;
        }

        byte[] digest() {
            if (left.isEmpty()) return chunkOutput(chunk, 0, used, 0, true);
            int[] cv = chunkCv(chunk, 0, used, chunks);
            var nodes = left.iterator();
            while (true) {
                int[] lhs = nodes.next();
                if (!nodes.hasNext()) return parentRoot(lhs, cv);
                cv = parentCv(lhs, cv);
            }
        }
    }

    private static byte[] rootOutput(byte[] input, int offset, int length) {
        if (length <= CHUNK_LEN) return chunkOutput(input, offset, length, 0, true);
        int chunks = (length + CHUNK_LEN - 1) >>> 10;
        int leftChunks = Integer.highestOneBit(chunks - 1);
        int leftLength = leftChunks << 10;
        int[] left = subtreeCv(input, offset, leftLength, 0);
        int[] right = subtreeCv(input, offset + leftLength, length - leftLength, leftChunks);
        return parentRoot(left, right);
    }

    private static byte[] parentRoot(int[] left, int[] right) {
        int[] parentBlock = new int[16];
        System.arraycopy(left, 0, parentBlock, 0, 8);
        System.arraycopy(right, 0, parentBlock, 8, 8);
        int[] words = compress(IV, parentBlock, 0, 64, PARENT | ROOT);
        return wordsToBytes(words, 0, HASH_SIZE);
    }

    /** Chaining value of a complete non-root subtree. */
    private static int[] subtreeCv(byte[] input, int offset, int length, long chunkCounter) {
        if (length <= CHUNK_LEN) return chunkCv(input, offset, length, chunkCounter);
        int chunks = (length + CHUNK_LEN - 1) >>> 10;
        int leftChunks = Integer.highestOneBit(chunks - 1);
        int leftLength = leftChunks << 10;
        int[] left = subtreeCv(input, offset, leftLength, chunkCounter);
        int[] right = subtreeCv(input, offset + leftLength, length - leftLength, chunkCounter + leftChunks);
        return parentCv(left, right);
    }

    private static int[] parentCv(int[] left, int[] right) {
        int[] parentBlock = new int[16];
        System.arraycopy(left, 0, parentBlock, 0, 8);
        System.arraycopy(right, 0, parentBlock, 8, 8);
        return java.util.Arrays.copyOf(compress(IV, parentBlock, 0, 64, PARENT), 8);
    }

    private static int[] chunkCv(byte[] input, int offset, int length, long chunkCounter) {
        int[] cv = IV.clone();
        int blocks = Math.max(1, (length + BLOCK_LEN - 1) / BLOCK_LEN);
        for (int block = 0; block < blocks; block++) {
            int start = block * BLOCK_LEN;
            int blockLength = Math.min(BLOCK_LEN, length - start);
            int flags = block == 0 ? CHUNK_START : 0;
            if (block == blocks - 1) flags |= CHUNK_END;
            cv = java.util.Arrays.copyOf(compressWords(cv, words(input, offset + start, blockLength),
                    chunkCounter, blockLength, flags), 8);
        }
        return cv;
    }

    private static byte[] chunkOutput(byte[] input, int offset, int length, long chunkCounter, boolean root) {
        int[] cv = IV.clone();
        int blocks = Math.max(1, (length + BLOCK_LEN - 1) / BLOCK_LEN);
        for (int block = 0; block < blocks; block++) {
            int start = block * BLOCK_LEN;
            int blockLength = Math.min(BLOCK_LEN, length - start);
            int flags = block == 0 ? CHUNK_START : 0;
            if (block == blocks - 1) flags |= CHUNK_END;
            if (root && block == blocks - 1) flags |= ROOT;
            int[] words = words(input, offset + start, blockLength);
            if (block == blocks - 1) return wordsToBytes(compress(cv, words, chunkCounter, blockLength, flags), 0, HASH_SIZE);
            cv = java.util.Arrays.copyOf(compress(cv, words, chunkCounter, blockLength, flags), 8);
        }
        throw new IllegalStateException("BLAKE3 chunk has no final block");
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
            state[i] ^= state[i + 8];
            state[i + 8] ^= cv[i];
        }
        return state;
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
