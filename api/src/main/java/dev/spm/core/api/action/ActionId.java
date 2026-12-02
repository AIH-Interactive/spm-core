package dev.spm.core.api.action;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Stable semantic identifier of a player action, for example {@code action.wave} or
 * {@code action.item_hold:sword}.
 *
 * <p>This is the <em>semantic</em> action vocabulary: what the player is doing, independent of
 * any model format or clip name. It is distinct from the controller commands in
 * {@code dev.spm.core.scene.CodedAction}, which tell an animation controller how to play a
 * clip; an {@code ActionId} never names a clip and never carries timing.
 *
 * <p>Keys are lower-case, start with the {@value #NAMESPACE} namespace and may carry one
 * {@code :variant} suffix and dotted sub-namespaces ({@code action.compat.tac}). A published key
 * is frozen forever: renaming one breaks every persisted binding and every wire peer.
 *
 * <p>The canonical ordinal of an ID is assigned by {@link ActionCatalog} (the catalog document
 * declares it explicitly and only ever appends), not by this value type; see
 * {@link ActionCatalog#ordinal(ActionId)}.
 *
 * @param key the full stable key, including the {@value #NAMESPACE} prefix
 */
public record ActionId(String key) implements Comparable<ActionId> {
    /** Namespace prefix shared by every action key. */
    public static final String NAMESPACE = "action.";
    /** Longest accepted key, in characters. */
    public static final int MAX_KEY_LENGTH = 96;

    private static final Pattern KEY = Pattern.compile("action\\.[a-z0-9_]+(?:\\.[a-z0-9_]+)*(?::[a-z0-9_]+)?");

    /**
     * Validates the key.
     *
     * @param key the full stable key
     */
    public ActionId {
        if (key == null) {
            throw new IllegalArgumentException("action key is null");
        }
        if (key.length() > MAX_KEY_LENGTH || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("invalid action key '" + key + "'");
        }
    }

    /**
     * Creates an ID from its full key.
     *
     * @param key the full stable key, such as {@code action.idle}
     * @return the ID
     * @throws IllegalArgumentException if the key is not a valid action key
     */
    public static ActionId of(String key) {
        return new ActionId(key);
    }

    /**
     * Tests whether a string is a syntactically valid action key.
     *
     * @param key candidate key, may be {@code null}
     * @return {@code true} if {@link #of(String)} would accept it
     */
    public static boolean isValidKey(String key) {
        return key != null && key.length() <= MAX_KEY_LENGTH && KEY.matcher(key).matches();
    }

    /**
     * Returns the key without the {@value #NAMESPACE} prefix.
     *
     * @return for {@code action.item_hold:sword}, {@code item_hold:sword}
     */
    public String path() {
        return key.substring(NAMESPACE.length());
    }

    /**
     * Returns the path without the variant suffix.
     *
     * @return for {@code action.item_hold:sword}, {@code item_hold}
     */
    public String base() {
        String path = path();
        int colon = path.indexOf(':');
        return colon < 0 ? path : path.substring(0, colon);
    }

    /**
     * Returns the variant suffix, if any.
     *
     * @return for {@code action.item_hold:sword}, {@code sword}; empty for {@code action.idle}
     */
    public Optional<String> variant() {
        int colon = key.indexOf(':');
        return colon < 0 ? Optional.empty() : Optional.of(key.substring(colon + 1));
    }

    @Override
    public int compareTo(ActionId other) {
        return key.compareTo(other.key);
    }

    @Override
    public String toString() {
        return key;
    }
}
