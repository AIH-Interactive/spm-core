package dev.spm.core.format.mxc;

/** Immutable constants of the YSGP2 asset-container wire format. */
public final class AssetContainerConstant {
    public static final int MAX_FILE_SIZE = 128 * 1024 * 1024;
    public static final int MAX_SUMMARY_SIZE = 16 * 1024;
    public static final int HEADER_SIZE = 64;
    public static final int HEADER_QUALIFIER_SIZE = 13;
    public static final int HEADER_SCHEMA_SIZE = 32;
    public static final int MAX_SCHEMA_PROPERTIES = Short.MAX_VALUE;
    public static final int MAX_CHUNK_COUNT = Short.MAX_VALUE;
    public static final int MAX_CHUNK_ALIGN_SHIFT = 8;
    public static final int HASH_SIZE = 32;
    public static final int VERIFICATION_PAYLOAD_HEADER_SIZE = HASH_SIZE + 2;
    public static final String VERIFICATION_CHUNK_TYPE = "verification";
    public static final String HASH_NAME = "BLAKE3";
    public static final String SIGN_NAME = "ED25519";
    public static final String ZSTD = "zstd";
    private static final byte[] MAGIC = {
            (byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'Y', 'S', 'G', 'P', '2', '\n', '\n'};

    private AssetContainerConstant() {}

    /** Returns a fresh copy of the exact {@code EF BB BF "YSGP2\\n\\n"} signature. */
    public static byte[] magic() { return MAGIC.clone(); }
}
