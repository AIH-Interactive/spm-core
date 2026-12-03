package dev.spm.core.scene;

/** Explicit resource policy for executable animation decoding; a format identifier grants no trust. */
public record AnimationDecodeLimits(int maximumKeys, int maximumExpressionTokens,
                                    int maximumExpressionCharacters, int maximumEventInstructions,
                                    int maximumExpressionDepth, int maximumTotalExpressionCharacters) {
    /**
     * Absolute ceiling for a single expression source, independent of profile.
     *
     * <p>Raised from 131 072 to 2 097 152 because real local YSM assets ship physics clips whose
     * <em>single</em> authored expression is 340-362 KB (104 bone channels each); the previous
     * ceiling rejected those clips outright and the host dropped them silently. This ceiling never
     * applies to network input: {@link #peer()} stays two orders of magnitude lower.</p>
     */
    public static final int MAX_EXPRESSION_CHARACTERS = 2_097_152;
    /** Absolute ceiling for the aggregate expression source of one library decode. */
    public static final int MAX_TOTAL_EXPRESSION_CHARACTERS = 134_217_728;
    /**
     * Absolute ceiling for the token count of a single expression.
     *
     * <p>Raised from 32 768 to 131 072 after measuring the same five physics clips above: their
     * single authored script needs 38 669-42 104 tokens, i.e. the previous ceiling rejected them
     * even after the character allowance was raised. {@link #peer()} keeps 16 384; nothing arriving
     * over the wire may use this ceiling.</p>
     */
    public static final int MAX_EXPRESSION_TOKENS = 131_072;
    /**
     * Absolute ceiling for the number of instructions attached to one timeline event.
     *
     * <p>Raised from 4096 after the same measured model showed its physics clips packing the whole
     * 104-channel script into a single timeline event; the count, not the source size, was the last
     * wall. Local trusted assets may use this ceiling; {@link #peer()} stays at 128.</p>
     */
    public static final int MAX_EVENT_INSTRUCTIONS = 65_536;
    /** Existing callers retain the original four Mi-character aggregate source allowance. */
    public AnimationDecodeLimits(int keys, int tokens, int characters, int instructions, int depth) {
        this(keys,tokens,characters,instructions,depth,4_194_304);
    }
    public AnimationDecodeLimits {
        if (maximumKeys < 1 || maximumKeys > 1_048_576
                || maximumExpressionTokens < 1 || maximumExpressionTokens > MAX_EXPRESSION_TOKENS
                || maximumExpressionCharacters < 1 || maximumExpressionCharacters > MAX_EXPRESSION_CHARACTERS
                || maximumEventInstructions < 1 || maximumEventInstructions > MAX_EVENT_INSTRUCTIONS
                || maximumExpressionDepth < 1 || maximumExpressionDepth > 128
                || maximumTotalExpressionCharacters < 1
                || maximumTotalExpressionCharacters > MAX_TOTAL_EXPRESSION_CHARACTERS)
            throw new IllegalArgumentException("Animation decode limits exceed supported bounds");
    }
    public static AnimationDecodeLimits genericDefaults() {
        return new AnimationDecodeLimits(65_536,8192,65_536,128,128);
    }
    /** Compatibility policy used by the existing YSM fromModel entry point. */
    public static AnimationDecodeLimits historicalYsm() {
        return new AnimationDecodeLimits(131_072,8192,131_072,4096,128);
    }
    /** Explicit local policy: the real corpus contains a 30.7M-character authored animation set. */
    public static AnimationDecodeLimits localYsm() {
        return new AnimationDecodeLimits(1_048_576,32_768,131_072,4096,128,33_554_432);
    }
    /**
     * Local policy for assets that exceed {@link #localYsm()} in a <em>single</em> expression.
     *
     * <p>Measured on a real 2026 YSM ship model: five physics clips each carry 104 bone channels and
     * one 340-362 KB authored expression, which {@link #localYsm()} rejects at 131 072 characters.
     * Only local, user-supplied files may use this profile; anything arriving over the wire must
     * stay on {@link #peer()}.</p>
     */
    public static AnimationDecodeLimits localTrusted() {
        return new AnimationDecodeLimits(1_048_576,MAX_EXPRESSION_TOKENS,MAX_EXPRESSION_CHARACTERS,MAX_EVENT_INSTRUCTIONS,128,
                MAX_TOTAL_EXPRESSION_CHARACTERS);
    }
    /** Network-supplied animation policy; its parser depth is intentionally lower. */
    public static AnimationDecodeLimits peer() {
        return new AnimationDecodeLimits(65_536,16_384,65_536,128,32);
    }
}
