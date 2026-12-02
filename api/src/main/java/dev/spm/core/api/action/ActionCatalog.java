package dev.spm.core.api.action;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The engine's immutable action vocabulary, loaded from
 * {@value #DEFAULT_RESOURCE}.
 *
 * <p>Loading is strict and fails fast with {@link ActionCatalogException}: invalid JSON, an
 * unknown key, channel, enum constant, bone token or format, a duplicate ID, a missing or
 * unused fallback group, a fallback target that does not exist or sits on another channel, and
 * any ordinal that is not exactly its position (contiguous {@code 0..N-1}, never reordered) all
 * reject the whole document. There is no silent fallback.
 *
 * <h2>Document shape</h2>
 * <pre>{@code
 * {
 *   "schema": "spm_core.action_catalog",
 *   "schemaVersion": 1,
 *   "channelDefaults": { "<CHANNEL>": { every descriptor field except id/ordinal/channel } },
 *   "fallbackGroups": { "<name>": { "chain": ["action.x", ...], "vanilla": true } },
 *   "actions": [ { "ordinal": 0, "id": "action.idle", "channel": "LOCOMOTION", ...overrides } ]
 * }
 * }</pre>
 * Descriptor fields are {@code priority}, {@code interrupt}, {@code blendIn}, {@code blendOut},
 * {@code playMode}, {@code firstPersonOnly}, {@code additive}, {@code bones},
 * {@code fallbackGroup} (string or {@code null}), {@code supports} and {@code requiredFor}.
 * Every channel must have defaults; an action entry overrides any of them.
 */
public final class ActionCatalog {
    /** Classpath location of the built-in catalog. */
    public static final String DEFAULT_RESOURCE = "/assets/spm_core/action_catalog/actions.json";
    /** The {@code schema} value every catalog document must declare. */
    public static final String SCHEMA = "spm_core.action_catalog";
    /** The only supported {@code schemaVersion}. */
    public static final int SCHEMA_VERSION = 1;
    /** Largest accepted document, in bytes. */
    public static final int MAX_DOCUMENT_BYTES = 1 << 20;

    private static final Set<String> TOP_LEVEL_KEYS = Set.of("schema", "schemaVersion", "channelDefaults", "fallbackGroups", "actions");
    private static final Set<String> FIELD_KEYS = Set.of("priority", "interrupt", "blendIn", "blendOut", "playMode",
            "firstPersonOnly", "additive", "bones", "fallbackGroup", "supports", "requiredFor");
    private static final Set<String> GROUP_KEYS = Set.of("chain", "vanilla");

    private final List<ActionDescriptor> descriptors;
    private final Map<ActionId, ActionDescriptor> byId;
    private final Map<String, FallbackGroup> groups;
    private final List<ActionId> ids;

    private ActionCatalog(List<ActionDescriptor> descriptors, Map<String, FallbackGroup> groups) {
        this.descriptors = List.copyOf(descriptors);
        Map<ActionId, ActionDescriptor> index = new HashMap<>();
        List<ActionId> idList = new ArrayList<>(descriptors.size());
        for (ActionDescriptor descriptor : descriptors) {
            index.put(descriptor.id(), descriptor);
            idList.add(descriptor.id());
        }
        this.byId = Collections.unmodifiableMap(index);
        this.groups = Collections.unmodifiableMap(new LinkedHashMap<>(groups));
        this.ids = List.copyOf(idList);
    }

    private static final class DefaultHolder {
        private static final ActionCatalog INSTANCE = loadResource();

        private DefaultHolder() {
        }

        private static ActionCatalog loadResource() {
            try (InputStream in = ActionCatalog.class.getResourceAsStream(DEFAULT_RESOURCE)) {
                if (in == null) {
                    throw new ActionCatalogException("built-in action catalog " + DEFAULT_RESOURCE + " is missing");
                }
                return load(in);
            } catch (IOException e) {
                throw new ActionCatalogException("cannot read built-in action catalog " + DEFAULT_RESOURCE, e);
            }
        }
    }

    /**
     * Returns the built-in catalog, loaded and validated once.
     *
     * @return the built-in catalog
     * @throws ActionCatalogException if the bundled document is missing or invalid
     */
    public static ActionCatalog defaultCatalog() {
        return DefaultHolder.INSTANCE;
    }

    /**
     * Loads a catalog from a UTF-8 stream. The stream is read fully but not closed.
     *
     * @param in the document bytes
     * @return the validated catalog
     * @throws IOException if reading fails
     * @throws ActionCatalogException if the document is invalid
     */
    public static ActionCatalog load(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_DOCUMENT_BYTES + 1);
        if (bytes.length > MAX_DOCUMENT_BYTES) {
            throw new ActionCatalogException("action catalog exceeds " + MAX_DOCUMENT_BYTES + " bytes");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ActionCatalogException("action catalog is not valid UTF-8", e);
        }
        if (text.startsWith("\uFEFF")) {
            throw new ActionCatalogException("action catalog must not start with a byte order mark");
        }
        return parse(text);
    }

    /**
     * Parses and validates a catalog document.
     *
     * @param json the document text
     * @return the validated catalog
     * @throws ActionCatalogException if the document is invalid
     */
    public static ActionCatalog parse(String json) {
        Map<String, Object> root = object(ActionJson.parse(json), "root");
        keys(root, TOP_LEVEL_KEYS, TOP_LEVEL_KEYS, "root");
        if (!SCHEMA.equals(root.get("schema"))) {
            throw new ActionCatalogException("root.schema must be \"" + SCHEMA + "\"");
        }
        int version = integer(root.get("schemaVersion"), "root.schemaVersion");
        if (version != SCHEMA_VERSION) {
            throw new ActionCatalogException("unsupported schemaVersion " + version + " (expected " + SCHEMA_VERSION + ")");
        }

        Map<String, Object> defaultsNode = object(root.get("channelDefaults"), "channelDefaults");
        EnumMap<ActionChannel, Map<String, Object>> defaults = new EnumMap<>(ActionChannel.class);
        for (Map.Entry<String, Object> entry : defaultsNode.entrySet()) {
            ActionChannel channel = enumValue(ActionChannel.class, entry.getKey(), "channelDefaults key");
            Map<String, Object> fields = object(entry.getValue(), "channelDefaults." + entry.getKey());
            keys(fields, FIELD_KEYS, FIELD_KEYS, "channelDefaults." + entry.getKey());
            defaults.put(channel, fields);
        }
        for (ActionChannel channel : ActionChannel.values()) {
            if (!defaults.containsKey(channel)) {
                throw new ActionCatalogException("channelDefaults is missing channel " + channel);
            }
        }

        Map<String, Object> groupsNode = object(root.get("fallbackGroups"), "fallbackGroups");
        Map<String, List<String>> rawChains = new LinkedHashMap<>();
        Map<String, Boolean> vanilla = new HashMap<>();
        for (Map.Entry<String, Object> entry : groupsNode.entrySet()) {
            String where = "fallbackGroups." + entry.getKey();
            Map<String, Object> group = object(entry.getValue(), where);
            keys(group, GROUP_KEYS, GROUP_KEYS, where);
            rawChains.put(entry.getKey(), strings(group.get("chain"), where + ".chain", true));
            vanilla.put(entry.getKey(), bool(group.get("vanilla"), where + ".vanilla"));
        }

        List<Object> actionNodes = array(root.get("actions"), "actions");
        if (actionNodes.isEmpty()) {
            throw new ActionCatalogException("actions must not be empty");
        }
        if (actionNodes.size() - 1 > ActionDescriptor.MAX_ORDINAL) {
            throw new ActionCatalogException("too many actions for the wire ordinal range");
        }
        Set<String> actionKeys = new HashSet<>(FIELD_KEYS);
        actionKeys.add("ordinal");
        actionKeys.add("id");
        actionKeys.add("channel");
        List<ActionDescriptor> descriptors = new ArrayList<>(actionNodes.size());
        Map<ActionId, ActionDescriptor> seen = new HashMap<>();
        for (int index = 0; index < actionNodes.size(); index++) {
            String where = "actions[" + index + "]";
            Map<String, Object> node = object(actionNodes.get(index), where);
            keys(node, actionKeys, Set.of("ordinal", "id", "channel"), where);
            int ordinal = integer(node.get("ordinal"), where + ".ordinal");
            if (ordinal != index) {
                throw new ActionCatalogException(where + ": ordinal " + ordinal + " must equal its position " + index
                        + " (ordinals are contiguous, append-only and never reordered)");
            }
            String key = string(node.get("id"), where + ".id");
            if (!ActionId.isValidKey(key)) {
                throw new ActionCatalogException(where + ": invalid action id '" + key + "'");
            }
            ActionId id = ActionId.of(key);
            where = where + " (" + key + ")";
            if (seen.containsKey(id)) {
                throw new ActionCatalogException(where + ": duplicate action id, first declared at ordinal " + seen.get(id).ordinal());
            }
            ActionChannel channel = enumValue(ActionChannel.class, string(node.get("channel"), where + ".channel"), where + ".channel");
            Map<String, Object> base = defaults.get(channel);
            ActionDescriptor descriptor;
            try {
                descriptor = new ActionDescriptor(id, ordinal, channel,
                        integer(field(node, base, "priority"), where + ".priority"),
                        enumValue(InterruptPolicy.class, string(field(node, base, "interrupt"), where + ".interrupt"), where + ".interrupt"),
                        integer(field(node, base, "blendIn"), where + ".blendIn"),
                        integer(field(node, base, "blendOut"), where + ".blendOut"),
                        enumValue(PlayMode.class, string(field(node, base, "playMode"), where + ".playMode"), where + ".playMode"),
                        bool(field(node, base, "firstPersonOnly"), where + ".firstPersonOnly"),
                        bool(field(node, base, "additive"), where + ".additive"),
                        bones(field(node, base, "bones"), where + ".bones"),
                        nullableString(field(node, base, "fallbackGroup"), where + ".fallbackGroup"),
                        formats(field(node, base, "supports"), where + ".supports"),
                        formats(field(node, base, "requiredFor"), where + ".requiredFor"));
            } catch (IllegalArgumentException e) {
                throw new ActionCatalogException(where + ": " + e.getMessage(), e);
            }
            if (descriptor.fallbackGroup() != null && !rawChains.containsKey(descriptor.fallbackGroup())) {
                throw new ActionCatalogException(where + ": unknown fallback group '" + descriptor.fallbackGroup() + "'");
            }
            seen.put(id, descriptor);
            descriptors.add(descriptor);
        }

        Map<String, FallbackGroup> groups = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : rawChains.entrySet()) {
            String name = entry.getKey();
            List<ActionId> chain = new ArrayList<>();
            for (String target : entry.getValue()) {
                if (!ActionId.isValidKey(target) || !seen.containsKey(ActionId.of(target))) {
                    throw new ActionCatalogException("fallbackGroups." + name + ": unknown fallback target '" + target + "'");
                }
                chain.add(ActionId.of(target));
            }
            try {
                groups.put(name, new FallbackGroup(name, chain, vanilla.get(name)));
            } catch (IllegalArgumentException e) {
                throw new ActionCatalogException("fallbackGroups." + name + ": " + e.getMessage(), e);
            }
        }
        Set<String> used = new HashSet<>();
        for (ActionDescriptor descriptor : descriptors) {
            if (descriptor.fallbackGroup() == null) {
                continue;
            }
            used.add(descriptor.fallbackGroup());
            for (ActionId target : groups.get(descriptor.fallbackGroup()).chain()) {
                ActionDescriptor targetDescriptor = seen.get(target);
                if (targetDescriptor.channel() != descriptor.channel()) {
                    throw new ActionCatalogException(descriptor.id() + ": fallback target " + target + " is on channel "
                            + targetDescriptor.channel() + ", not " + descriptor.channel());
                }
            }
        }
        for (String name : groups.keySet()) {
            if (!used.contains(name)) {
                throw new ActionCatalogException("fallbackGroups." + name + " is not referenced by any action");
            }
        }
        return new ActionCatalog(descriptors, groups);
    }

    // ---- queries -------------------------------------------------------------------------

    /**
     * Returns every descriptor in ordinal order.
     *
     * @return immutable list; index equals ordinal
     */
    public List<ActionDescriptor> descriptors() {
        return descriptors;
    }

    /**
     * Returns every ID in ordinal order.
     *
     * @return immutable list; index equals ordinal
     */
    public List<ActionId> ids() {
        return ids;
    }

    /**
     * Returns every ID key in ordinal order, suitable as an append-only wire baseline.
     *
     * @return immutable list of keys
     */
    public List<String> idKeys() {
        List<String> keys = new ArrayList<>(ids.size());
        for (ActionId id : ids) {
            keys.add(id.key());
        }
        return List.copyOf(keys);
    }

    /**
     * Returns the number of actions.
     *
     * @return the catalog size
     */
    public int size() {
        return descriptors.size();
    }

    /**
     * Tests whether an ID is in the vocabulary.
     *
     * @param id the ID
     * @return {@code true} if known
     */
    public boolean contains(ActionId id) {
        return byId.containsKey(id);
    }

    /**
     * Looks up a descriptor.
     *
     * @param id the ID
     * @return the descriptor, or empty if the ID is not in the vocabulary
     */
    public Optional<ActionDescriptor> find(ActionId id) {
        return Optional.ofNullable(byId.get(id));
    }

    /**
     * Looks up a descriptor that must exist.
     *
     * @param id the ID
     * @return the descriptor
     * @throws IllegalArgumentException if the ID is not in the vocabulary
     */
    public ActionDescriptor require(ActionId id) {
        ActionDescriptor descriptor = byId.get(id);
        if (descriptor == null) {
            throw new IllegalArgumentException("unknown action " + id);
        }
        return descriptor;
    }

    /**
     * Returns the canonical ordinal of an ID.
     *
     * @param id the ID
     * @return the ordinal
     * @throws IllegalArgumentException if the ID is not in the vocabulary
     */
    public int ordinal(ActionId id) {
        return require(id).ordinal();
    }

    /**
     * Returns the descriptor with a given ordinal.
     *
     * @param ordinal the ordinal
     * @return the descriptor, or empty if out of range (for example sent by a newer peer)
     */
    public Optional<ActionDescriptor> byOrdinal(int ordinal) {
        return ordinal >= 0 && ordinal < descriptors.size() ? Optional.of(descriptors.get(ordinal)) : Optional.empty();
    }

    /**
     * Returns the descriptors on one channel, in ordinal order.
     *
     * @param channel the channel
     * @return immutable list
     */
    public List<ActionDescriptor> channel(ActionChannel channel) {
        List<ActionDescriptor> result = new ArrayList<>();
        for (ActionDescriptor descriptor : descriptors) {
            if (descriptor.channel() == channel) {
                result.add(descriptor);
            }
        }
        return List.copyOf(result);
    }

    /**
     * Returns every fallback group, in document order.
     *
     * @return immutable map from name to group
     */
    public Map<String, FallbackGroup> fallbackGroups() {
        return groups;
    }

    /**
     * Returns a fallback group by name.
     *
     * @param name the group name
     * @return the group, or empty
     */
    public Optional<FallbackGroup> fallbackGroup(String name) {
        return Optional.ofNullable(groups.get(name));
    }

    /**
     * Returns the fallback IDs tried after an action itself, excluding the action.
     *
     * @param id the action
     * @return immutable ordered list, empty when the action has no group
     * @throws IllegalArgumentException if the ID is not in the vocabulary
     */
    public List<ActionId> fallbackChain(ActionId id) {
        ActionDescriptor descriptor = require(id);
        if (descriptor.fallbackGroup() == null) {
            return List.of();
        }
        List<ActionId> chain = new ArrayList<>();
        for (ActionId target : groups.get(descriptor.fallbackGroup()).chain()) {
            if (!target.equals(id)) {
                chain.add(target);
            }
        }
        return List.copyOf(chain);
    }

    /**
     * Tests whether the Host's procedural vanilla humanoid pose may stand in for an action.
     *
     * @param id the action
     * @return {@code true} if the action's fallback group allows vanilla fallback
     * @throws IllegalArgumentException if the ID is not in the vocabulary
     */
    public boolean vanillaFallback(ActionId id) {
        ActionDescriptor descriptor = require(id);
        return descriptor.fallbackGroup() != null && groups.get(descriptor.fallbackGroup()).vanilla();
    }

    /**
     * Returns the IDs a format must be able to resolve, in ordinal order.
     *
     * @param format the format family
     * @return immutable ordered set
     */
    public Set<ActionId> requiredFor(ActionFormatKind format) {
        Set<ActionId> result = new LinkedHashSet<>();
        for (ActionDescriptor descriptor : descriptors) {
            if (descriptor.requiredFor(format)) {
                result.add(descriptor.id());
            }
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * Returns the IDs a format can resolve at all, in ordinal order.
     *
     * @param format the format family
     * @return immutable ordered set
     */
    public Set<ActionId> supportedBy(ActionFormatKind format) {
        Set<ActionId> result = new LinkedHashSet<>();
        for (ActionDescriptor descriptor : descriptors) {
            if (descriptor.supports(format)) {
                result.add(descriptor.id());
            }
        }
        return Collections.unmodifiableSet(result);
    }

    // ---- strict JSON accessors --------------------------------------------------------------

    private static Object field(Map<String, Object> node, Map<String, Object> defaults, String key) {
        return node.containsKey(key) ? node.get(key) : defaults.get(key);
    }

    private static void keys(Map<String, Object> node, Set<String> allowed, Set<String> required, String where) {
        for (String key : node.keySet()) {
            if (!allowed.contains(key)) {
                throw new ActionCatalogException(where + ": unknown key \"" + key + "\"");
            }
        }
        for (String key : required) {
            if (!node.containsKey(key)) {
                throw new ActionCatalogException(where + ": missing key \"" + key + "\"");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String where) {
        if (!(value instanceof Map)) {
            throw new ActionCatalogException(where + " must be an object");
        }
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> array(Object value, String where) {
        if (!(value instanceof List)) {
            throw new ActionCatalogException(where + " must be an array");
        }
        return (List<Object>) value;
    }

    private static String string(Object value, String where) {
        if (!(value instanceof String)) {
            throw new ActionCatalogException(where + " must be a string");
        }
        return (String) value;
    }

    private static String nullableString(Object value, String where) {
        return value == ActionJson.NULL ? null : string(value, where);
    }

    private static boolean bool(Object value, String where) {
        if (!(value instanceof Boolean)) {
            throw new ActionCatalogException(where + " must be a boolean");
        }
        return (Boolean) value;
    }

    private static int integer(Object value, String where) {
        if (value instanceof BigDecimal || !(value instanceof Long)) {
            throw new ActionCatalogException(where + " must be an integer");
        }
        long number = (Long) value;
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new ActionCatalogException(where + " is out of int range");
        }
        return (int) number;
    }

    private static List<String> strings(Object value, String where, boolean allowEmpty) {
        List<Object> items = array(value, where);
        if (!allowEmpty && items.isEmpty()) {
            throw new ActionCatalogException(where + " must not be empty");
        }
        List<String> result = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            result.add(string(items.get(i), where + "[" + i + "]"));
        }
        return result;
    }

    private static BoneTargets bones(Object value, String where) {
        try {
            return BoneTargets.parse(strings(value, where, false));
        } catch (IllegalArgumentException e) {
            throw new ActionCatalogException(where + ": " + e.getMessage(), e);
        }
    }

    private static Set<ActionFormatKind> formats(Object value, String where) {
        EnumSet<ActionFormatKind> result = EnumSet.noneOf(ActionFormatKind.class);
        for (String name : strings(value, where, true)) {
            if (!result.add(enumValue(ActionFormatKind.class, name, where))) {
                throw new ActionCatalogException(where + ": duplicate format " + name);
            }
        }
        return result;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String name, String where) {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(name)) {
                return constant;
            }
        }
        throw new ActionCatalogException(where + ": unknown " + type.getSimpleName() + " '" + name + "'");
    }
}
