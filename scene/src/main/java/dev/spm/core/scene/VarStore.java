package dev.spm.core.scene;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * Compact open-addressed variable table for Molang {@code v.*} storage.
 *
 * <p>Numeric values are stored unboxed in {@link #numbers} (avoiding {@link MolangValue.NumberValue}
 * allocation on every assignment and read). Key layout ({@link #keys}, {@link #keyHashes},
 * {@link #table}) and {@link #dottedIndex} are shared copy-on-write across frames via
 * {@link #freezeCopy()} and {@link #mutableCopy()}, so steady-state frame isolation copies only the
 * three flat value arrays instead of rebuilding multiple {@code HashMap}s and rescanning dotted keys.</p>
 */
final class VarStore {
    static final int MAX_CAPACITY = 4096;
    private static final byte TAG_EMPTY = 0;
    private static final byte TAG_NUMBER = 1;
    private static final byte TAG_OBJECT = 2;

    private static final String[] EMPTY_STRINGS = new String[0];
    private static final int[] EMPTY_INTS = new int[0];
    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final double[] EMPTY_DOUBLES = new double[0];
    private static final MolangValue[] EMPTY_VALUES = new MolangValue[0];

    private String[] keys;
    private int[] keyHashes;
    byte[] tags;
    double[] numbers;
    MolangValue[] objects;
    /** Open-addressed table: 0 = empty, -1 = tombstone, >0 = slot + 1. */
    private int[] table;
    private int slotCount;
    private int liveCount;
    private int usedTableSlots;
    private int structCount;
    private DottedIndex dottedIndex;
    private boolean keysShared;
    private boolean dottedShared;
    private final boolean frozen;
    /** Cached immutable snapshot invalidated on any write to this mutable store. */
    VarStore cachedFrozen;
    /** Identity token changed when keys are added/rehashed (used to publish steady-state SlotBinding). */
    Object layoutToken;
    /** Identity token changed ONLY when existing slot indices move (compactSlots) or on a new empty store. */
    Object compactToken;

    private VarStore(
            String[] keys, int[] keyHashes, byte[] tags, double[] numbers, MolangValue[] objects,
            int[] table, int slotCount, int liveCount, int usedTableSlots, int structCount,
            DottedIndex dottedIndex, boolean keysShared, boolean dottedShared, boolean frozen,
            Object layoutToken, Object compactToken) {
        this.keys = keys;
        this.keyHashes = keyHashes;
        this.tags = tags;
        this.numbers = numbers;
        this.objects = objects;
        this.table = table;
        this.slotCount = slotCount;
        this.liveCount = liveCount;
        this.usedTableSlots = usedTableSlots;
        this.structCount = structCount;
        this.dottedIndex = dottedIndex;
        this.keysShared = keysShared;
        this.dottedShared = dottedShared;
        this.frozen = frozen;
        this.layoutToken = layoutToken;
        this.compactToken = compactToken;
    }

    static final VarStore EMPTY = new VarStore(
            EMPTY_STRINGS, EMPTY_INTS, EMPTY_BYTES, EMPTY_DOUBLES, EMPTY_VALUES,
            EMPTY_INTS, 0, 0, 0, 0, null, true, true, true, new Object(), new Object());

    static VarStore createEmpty() {
        Object tok = new Object();
        return new VarStore(
                new String[8], new int[8], new byte[8], new double[8], new MolangValue[8],
                new int[16], 0, 0, 0, 0, null, false, false, false, tok, tok);
    }

    static VarStore fromNumericMap(Map<String, Double> source) {
        Objects.requireNonNull(source);
        if (source.size() > MAX_CAPACITY) {
            throw new IllegalArgumentException("At most 4096 numeric slots");
        }
        if (source.isEmpty()) return createEmpty();
        int cap = Math.max(8, nextPowerOfTwo(source.size()));
        int tableLen = Math.max(16, nextPowerOfTwo(source.size() * 2));
        Object tok = new Object();
        VarStore store = new VarStore(
                new String[cap], new int[cap], new byte[cap], new double[cap], new MolangValue[cap],
                new int[tableLen], 0, 0, 0, 0, null, false, false, false, tok, tok);
        source.forEach((rawKey, rawValue) -> {
            String key = Objects.requireNonNull(rawKey).toLowerCase(Locale.ROOT);
            double value = MolangContext.finite(Objects.requireNonNull(rawValue));
            int hash = mixHash(key);
            int existing = store.findSlot(key, hash);
            if (existing >= 0 && store.tags[existing] != TAG_EMPTY) {
                throw new IllegalArgumentException("Duplicate case-insensitive numeric key: " + rawKey);
            }
            store.insertNewNumber(key, hash, value, key.indexOf('.') >= 0);
        });
        return store;
    }

    static VarStore fromTypedMap(Map<String, MolangValue> source) {
        Objects.requireNonNull(source);
        if (source.size() > MAX_CAPACITY) {
            throw new IllegalArgumentException("At most 4096 variables");
        }
        if (source.isEmpty()) return createEmpty();
        int cap = Math.max(8, nextPowerOfTwo(source.size()));
        int tableLen = Math.max(16, nextPowerOfTwo(source.size() * 2));
        Object tok = new Object();
        VarStore store = new VarStore(
                new String[cap], new int[cap], new byte[cap], new double[cap], new MolangValue[cap],
                new int[tableLen], 0, 0, 0, 0, null, false, false, false, tok, tok);
        source.forEach((rawKey, rawValue) -> {
            String key = Objects.requireNonNull(rawKey).toLowerCase(Locale.ROOT);
            MolangValue value = Objects.requireNonNull(rawValue);
            int hash = mixHash(key);
            int existing = store.findSlot(key, hash);
            if (existing >= 0 && store.tags[existing] != TAG_EMPTY) {
                throw new IllegalArgumentException("Duplicate variable: " + rawKey);
            }
            if (value instanceof MolangValue.NumberValue nv) {
                store.insertNewNumber(key, hash, nv.value(), key.indexOf('.') >= 0);
            } else {
                store.insertNewObject(key, hash, value, key.indexOf('.') >= 0);
            }
        });
        return store;
    }

    static VarStore fromFrozenTypedMap(Map<String, MolangValue> source) {
        if (source == null || source.isEmpty()) return EMPTY;
        return fromTypedMap(source).freezeInPlace();
    }

    /**
     * Creates a frozen {@link VarStore} with pre-allocated empty slots for all statically known
     * {@code v.*} variable names so every entity instance derived via {@link #mutableCopy()} shares
     * an identical {@link #layoutToken} and hits pre-bound {@link MolangBytecode} slots on frame 0.
     */
    static VarStore createLayoutTemplate(java.util.Collection<String> variableNames) {
        if (variableNames == null || variableNames.isEmpty()) return EMPTY;
        java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>(variableNames.size());
        for (String raw : variableNames) {
            if (raw == null || raw.isEmpty()) continue;
            String normalized = raw.toLowerCase(Locale.ROOT);
            unique.add(normalized);
            if (unique.size() >= MAX_CAPACITY) break;
        }
        if (unique.isEmpty()) return EMPTY;
        int n = unique.size();
        int cap = Math.min(MAX_CAPACITY, Math.max(8, nextPowerOfTwo(n)));
        int tableLen = Math.max(16, nextPowerOfTwo(n * 2));
        Object tok = new Object();
        VarStore store = new VarStore(
                new String[cap], new int[cap], new byte[cap], new double[cap], new MolangValue[cap],
                new int[tableLen], 0, 0, 0, 0, null, false, false, false, tok, tok);
        int mask = tableLen - 1;
        int slot = 0;
        for (String key : unique) {
            int hash = mixHash(key);
            store.keys[slot] = key;
            store.keyHashes[slot] = hash;
            int idx = hash & mask;
            while (store.table[idx] != 0) idx = (idx + 1) & mask;
            store.table[idx] = slot + 1;
            slot++;
        }
        store.slotCount = slot;
        store.usedTableSlots = slot;
        return store.freezeInPlace();
    }

    /** Returns an immutable snapshot safe to share across frames and threads without further writes. */
    VarStore freezeCopy() {
        if (slotCount == 0) return EMPTY;
        if (frozen) return this;
        VarStore cached = this.cachedFrozen;
        if (cached != null) return cached;
        this.keysShared = true;
        this.dottedShared = true;
        VarStore snapshot = new VarStore(
                this.keys,
                this.keyHashes,
                Arrays.copyOf(this.tags, this.slotCount),
                Arrays.copyOf(this.numbers, this.slotCount),
                Arrays.copyOf(this.objects, this.slotCount),
                this.table,
                this.slotCount,
                this.liveCount,
                this.usedTableSlots,
                this.structCount,
                this.dottedIndex,
                true,
                true,
                true,
                this.layoutToken,
                this.compactToken);
        this.cachedFrozen = snapshot;
        return snapshot;
    }

    private VarStore freezeInPlace() {
        if (slotCount == 0) return EMPTY;
        return new VarStore(
                this.keys, this.keyHashes, this.tags, this.numbers, this.objects,
                this.table, this.slotCount, this.liveCount, this.usedTableSlots,
                this.structCount, this.dottedIndex, true, true, true, this.layoutToken, this.compactToken);
    }

    /** Returns a mutable working copy of this store (safe to call concurrently on a frozen store). */
    VarStore mutableCopy() {
        if (slotCount == 0) return createEmpty();
        if (!frozen) {
            this.keysShared = true;
            this.dottedShared = true;
        }
        int cap = this.keys.length;
        return new VarStore(
                this.keys,
                this.keyHashes,
                Arrays.copyOf(this.tags, cap),
                Arrays.copyOf(this.numbers, cap),
                Arrays.copyOf(this.objects, cap),
                this.table,
                this.slotCount,
                this.liveCount,
                this.usedTableSlots,
                this.structCount,
                this.dottedIndex,
                true,
                true,
                false,
                this.layoutToken,
                this.compactToken);
    }

    /**
     * Restores this live candidate table in place from an immutable savepoint. Overlays of one
     * frame share the table object, so replacing a field would only detach one overlay while
     * leaving partial writes visible to the owner and later controllers. The receiver must be a
     * mutable candidate (never a published/frozen snapshot).
     */
    void restoreFrom(VarStore savepoint) {
        if (frozen) throw new IllegalStateException("Cannot restore into a frozen variable snapshot");
        int cap = savepoint.keys.length;
        int copyLen = savepoint.slotCount;
        if (savepoint.frozen) {
            keys = savepoint.keys;
            keyHashes = savepoint.keyHashes;
            if (tags.length >= cap) {
                System.arraycopy(savepoint.tags, 0, tags, 0, copyLen);
                if (cap > copyLen) Arrays.fill(tags, copyLen, cap, TAG_EMPTY);
                System.arraycopy(savepoint.numbers, 0, numbers, 0, copyLen);
                System.arraycopy(savepoint.objects, 0, objects, 0, copyLen);
                if (cap > copyLen) Arrays.fill(objects, copyLen, cap, null);
            } else {
                tags = Arrays.copyOf(savepoint.tags, cap);
                numbers = Arrays.copyOf(savepoint.numbers, cap);
                objects = Arrays.copyOf(savepoint.objects, cap);
            }
            table = savepoint.table;
            slotCount = copyLen;
            liveCount = savepoint.liveCount;
            usedTableSlots = savepoint.usedTableSlots;
            structCount = savepoint.structCount;
            dottedIndex = savepoint.dottedIndex;
            keysShared = true;
            dottedShared = true;
            layoutToken = savepoint.layoutToken;
            compactToken = savepoint.compactToken;
            cachedFrozen = savepoint;
            return;
        }
        VarStore source = savepoint.mutableCopy();
        keys = source.keys;
        keyHashes = source.keyHashes;
        tags = Arrays.copyOf(source.tags, cap);
        numbers = Arrays.copyOf(source.numbers, cap);
        objects = Arrays.copyOf(source.objects, cap);
        table = source.table;
        slotCount = source.slotCount;
        liveCount = source.liveCount;
        usedTableSlots = source.usedTableSlots;
        structCount = source.structCount;
        dottedIndex = source.dottedIndex;
        keysShared = true;
        dottedShared = true;
        layoutToken = source.layoutToken;
        compactToken = source.compactToken;
        cachedFrozen = null;
    }

    static int mixHash(String key) {
        int h = key.hashCode();
        return h ^ (h >>> 16);
    }

    int size() {
        return liveCount;
    }

    boolean isEmpty() {
        return liveCount == 0;
    }

    int findSlot(String key, int hash) {
        int[] tbl = this.table;
        int len = tbl.length;
        if (len == 0) return -1;
        int mask = len - 1;
        int idx = hash & mask;
        String[] k = this.keys;
        int[] h = this.keyHashes;
        while (true) {
            int entry = tbl[idx];
            if (entry == 0) return -1;
            if (entry > 0) {
                int slot = entry - 1;
                if (h[slot] == hash) {
                    String existing = k[slot];
                    if (existing == key || existing.equals(key)) return slot;
                }
            }
            idx = (idx + 1) & mask;
        }
    }

    double readSlotNumber(int slot) {
        byte tag = tags[slot];
        if (tag == TAG_NUMBER) return numbers[slot];
        return tag == TAG_OBJECT ? objects[slot].number() : 0.0;
    }

    void loadSlotInto(int slot, MolangValue[] oStack, double[] ovNumStack, int sp) {
        byte tag = tags[slot];
        if (tag == TAG_NUMBER) {
            oStack[sp] = null;
            ovNumStack[sp] = numbers[slot];
        } else {
            oStack[sp] = tag == TAG_OBJECT ? objects[slot] : MolangValue.Missing.INSTANCE;
        }
    }

    double getSimpleNumber(String name, int hash) {
        int slot = findSlot(name, hash);
        if (slot < 0) return 0.0;
        byte tag = tags[slot];
        if (tag == TAG_NUMBER) return numbers[slot];
        return tag == TAG_OBJECT ? objects[slot].number() : 0.0;
    }

    MolangValue getSimpleValue(String name, int hash) {
        int slot = findSlot(name, hash);
        if (slot < 0) return MolangValue.Missing.INSTANCE;
        byte tag = tags[slot];
        if (tag == TAG_NUMBER) return MolangValue.number(numbers[slot]);
        return tag == TAG_OBJECT ? objects[slot] : MolangValue.Missing.INSTANCE;
    }

    /** Loads a variable into the VM's unboxed-aware value stack without boxing numbers. */
    void loadSimpleInto(String name, int hash, MolangValue[] oStack, double[] ovNumStack, int sp) {
        int slot = findSlot(name, hash);
        if (slot < 0) {
            oStack[sp] = MolangValue.Missing.INSTANCE;
            return;
        }
        byte tag = tags[slot];
        if (tag == TAG_NUMBER) {
            oStack[sp] = null;
            ovNumStack[sp] = numbers[slot];
        } else {
            oStack[sp] = tag == TAG_OBJECT ? objects[slot] : MolangValue.Missing.INSTANCE;
        }
    }

    /** Loads a 2-segment dotted variable into the VM's unboxed-aware value stack without boxing numbers. */
    void load2Into(String fullName, int fullHash, String parent, int parentHash, String child,
                   MolangValue[] oStack, double[] ovNumStack, int sp) {
        if (structCount > 0) {
            int pSlot = findSlot(parent, parentHash);
            if (pSlot >= 0 && tags[pSlot] == TAG_OBJECT && objects[pSlot] instanceof MolangValue.StructValue owner) {
                MolangValue v = owner.fieldLowercase(child);
                if (v instanceof MolangValue.NumberValue nv) {
                    oStack[sp] = null;
                    ovNumStack[sp] = nv.value();
                } else {
                    oStack[sp] = v;
                }
                return;
            }
        }
        loadSimpleInto(fullName, fullHash, oStack, ovNumStack, sp);
    }

    double get2Number(String fullName, int fullHash, String parent, int parentHash, String child) {
        if (structCount > 0) {
            int pSlot = findSlot(parent, parentHash);
            if (pSlot >= 0 && tags[pSlot] == TAG_OBJECT && objects[pSlot] instanceof MolangValue.StructValue owner) {
                return owner.fieldLowercase(child).number();
            }
        }
        return getSimpleNumber(fullName, fullHash);
    }

    MolangValue get2Value(String fullName, int fullHash, String parent, int parentHash, String child) {
        if (structCount > 0) {
            int pSlot = findSlot(parent, parentHash);
            if (pSlot >= 0 && tags[pSlot] == TAG_OBJECT && objects[pSlot] instanceof MolangValue.StructValue owner) {
                return owner.fieldLowercase(child);
            }
        }
        return getSimpleValue(fullName, fullHash);
    }

    MolangValue getDottedValue(String name) {
        int hash = mixHash(name);
        MolangValue exact = getSimpleValue(name, hash);
        if (exact != MolangValue.Missing.INSTANCE) return exact;
        if (structCount > 0) {
            for (int dot = name.lastIndexOf('.'); dot >= 0; dot = name.lastIndexOf('.', dot - 1)) {
                String prefix = name.substring(0, dot);
                int pSlot = findSlot(prefix, mixHash(prefix));
                if (pSlot >= 0 && tags[pSlot] == TAG_OBJECT) {
                    return objects[pSlot].field(name.substring(dot + 1));
                }
            }
        }
        return MolangValue.Missing.INSTANCE;
    }

    int setSimpleNumberSlot(String name, int hash, double value) {
        cachedFrozen = null;
        int slot = findSlot(name, hash);
        if (slot >= 0) {
            byte prevTag = tags[slot];
            if (prevTag == TAG_EMPTY) {
                if (liveCount >= MAX_CAPACITY) {
                    throw new MolangException(MolangException.Reason.CAPACITY, "Persistent variable capacity exceeded");
                }
                liveCount++;
            } else if (prevTag == TAG_OBJECT) {
                if (objects[slot] instanceof MolangValue.StructValue) structCount--;
                objects[slot] = null;
            }
            tags[slot] = TAG_NUMBER;
            numbers[slot] = value;
            return slot;
        }
        if (liveCount >= MAX_CAPACITY) {
            throw new MolangException(MolangException.Reason.CAPACITY, "Persistent variable capacity exceeded");
        }
        return insertNewNumber(name, hash, value, false);
    }

    void setSimpleNumber(String name, int hash, double value) {
        setSimpleNumberSlot(name, hash, value);
    }

    int setSimpleValueSlot(String name, int hash, MolangValue value, ScriptBudget budget) {
        cachedFrozen = null;
        if (value instanceof MolangValue.NumberValue nv) {
            return setSimpleNumberSlot(name, hash, nv.value());
        }
        if (value == MolangValue.Missing.INSTANCE) {
            removeKey(name, hash, false);
            return -1;
        }
        int slot = findSlot(name, hash);
        boolean wasEmpty = slot < 0 || tags[slot] == TAG_EMPTY;
        if (wasEmpty && liveCount >= MAX_CAPACITY) {
            throw new MolangException(MolangException.Reason.CAPACITY, "Persistent variable capacity exceeded");
        }
        if (value instanceof MolangValue.StructValue && dottedIndex != null) {
            removeDottedChildren(name, budget);
        }
        if (slot >= 0) {
            boolean wasStruct = tags[slot] == TAG_OBJECT && objects[slot] instanceof MolangValue.StructValue;
            boolean isStruct = value instanceof MolangValue.StructValue;
            if (wasEmpty) liveCount++;
            if (wasStruct != isStruct) structCount += isStruct ? 1 : -1;
            tags[slot] = TAG_OBJECT;
            objects[slot] = value;
            return slot;
        }
        return insertNewObject(name, hash, value, false);
    }

    void setSimpleValue(String name, int hash, MolangValue value, ScriptBudget budget) {
        setSimpleValueSlot(name, hash, value, budget);
    }

    int set2NumberSlot(String fullName, int fullHash, String parent, int parentHash, String child,
                       double value, int[] depth, MolangContext context) {
        cachedFrozen = null;
        if (structCount > 0) {
            int pSlot = findSlot(parent, parentHash);
            if (pSlot >= 0 && tags[pSlot] == TAG_OBJECT && objects[pSlot] instanceof MolangValue.StructValue owner) {
                objects[pSlot] = context.propertySingle(owner, child, MolangValue.number(value), depth);
                return -2;
            }
        }
        int slot = findSlot(fullName, fullHash);
        if (slot >= 0) {
            byte prevTag = tags[slot];
            if (prevTag == TAG_EMPTY) {
                if (liveCount >= MAX_CAPACITY) {
                    throw new MolangException(MolangException.Reason.CAPACITY, "Persistent variable capacity exceeded");
                }
                liveCount++;
                indexDottedKey(fullName);
            } else if (prevTag == TAG_OBJECT) {
                if (objects[slot] instanceof MolangValue.StructValue) structCount--;
                objects[slot] = null;
            }
            tags[slot] = TAG_NUMBER;
            numbers[slot] = value;
            return slot;
        }
        if (liveCount >= MAX_CAPACITY) {
            throw new MolangException(MolangException.Reason.CAPACITY, "Persistent variable capacity exceeded");
        }
        return insertNewNumber(fullName, fullHash, value, true);
    }

    void set2Number(String fullName, int fullHash, String parent, int parentHash, String child,
                    double value, int[] depth, MolangContext context) {
        set2NumberSlot(fullName, fullHash, parent, parentHash, child, value, depth, context);
    }

    int set2ValueSlot(String fullName, int fullHash, String parent, int parentHash, String child,
                      MolangValue value, int[] depth, MolangContext context) {
        cachedFrozen = null;
        if (value instanceof MolangValue.NumberValue nv) {
            return set2NumberSlot(fullName, fullHash, parent, parentHash, child, nv.value(), depth, context);
        }
        if (structCount > 0) {
            int pSlot = findSlot(parent, parentHash);
            if (pSlot >= 0 && tags[pSlot] == TAG_OBJECT && objects[pSlot] instanceof MolangValue.StructValue owner) {
                objects[pSlot] = context.propertySingle(owner, child, value, depth);
                return -2;
            }
        }
        if (value == MolangValue.Missing.INSTANCE) {
            removeKey(fullName, fullHash, true);
            return -1;
        }
        int slot = findSlot(fullName, fullHash);
        boolean wasEmpty = slot < 0 || tags[slot] == TAG_EMPTY;
        if (wasEmpty && liveCount >= MAX_CAPACITY) {
            throw new MolangException(MolangException.Reason.CAPACITY, "Persistent variable capacity exceeded");
        }
        if (value instanceof MolangValue.StructValue && dottedIndex != null) {
            removeDottedChildren(fullName, context.budget());
        }
        if (slot >= 0) {
            boolean wasStruct = tags[slot] == TAG_OBJECT && objects[slot] instanceof MolangValue.StructValue;
            boolean isStruct = value instanceof MolangValue.StructValue;
            if (wasEmpty) {
                liveCount++;
                indexDottedKey(fullName);
            }
            if (wasStruct != isStruct) structCount += isStruct ? 1 : -1;
            tags[slot] = TAG_OBJECT;
            objects[slot] = value;
            return slot;
        }
        return insertNewObject(fullName, fullHash, value, true);
    }

    void set2Value(String fullName, int fullHash, String parent, int parentHash, String child,
                   MolangValue value, int[] depth, MolangContext context) {
        set2ValueSlot(fullName, fullHash, parent, parentHash, child, value, depth, context);
    }

    void setDottedValue(String name, MolangValue value, MolangContext context) {
        cachedFrozen = null;
        if (structCount > 0) {
            for (int dot = name.lastIndexOf('.'); dot >= 0; dot = name.lastIndexOf('.', dot - 1)) {
                String prefix = name.substring(0, dot);
                int pSlot = findSlot(prefix, mixHash(prefix));
                if (pSlot >= 0 && tags[pSlot] == TAG_OBJECT && objects[pSlot] instanceof MolangValue.StructValue owner) {
                    objects[pSlot] = context.property(owner, name.substring(dot + 1), value);
                    return;
                }
            }
        }
        int hash = mixHash(name);
        boolean hasDot = name.indexOf('.') >= 0;
        if (value == MolangValue.Missing.INSTANCE) {
            removeKey(name, hash, hasDot);
            return;
        }
        int slot = findSlot(name, hash);
        boolean wasEmpty = slot < 0 || tags[slot] == TAG_EMPTY;
        if (wasEmpty && liveCount >= MAX_CAPACITY) {
            throw new MolangException(MolangException.Reason.CAPACITY, "Persistent variable capacity exceeded");
        }
        if (value instanceof MolangValue.StructValue && dottedIndex != null) {
            removeDottedChildren(name, context.budget());
        }
        if (value instanceof MolangValue.NumberValue nv) {
            if (slot >= 0) {
                if (wasEmpty) {
                    liveCount++;
                    if (hasDot) indexDottedKey(name);
                } else if (tags[slot] == TAG_OBJECT) {
                    if (objects[slot] instanceof MolangValue.StructValue) structCount--;
                    objects[slot] = null;
                }
                tags[slot] = TAG_NUMBER;
                numbers[slot] = nv.value();
            } else {
                insertNewNumber(name, hash, nv.value(), hasDot);
            }
            return;
        }
        if (slot >= 0) {
            boolean wasStruct = tags[slot] == TAG_OBJECT && objects[slot] instanceof MolangValue.StructValue;
            boolean isStruct = value instanceof MolangValue.StructValue;
            if (wasEmpty) {
                liveCount++;
                if (hasDot) indexDottedKey(name);
            }
            if (wasStruct != isStruct) structCount += isStruct ? 1 : -1;
            tags[slot] = TAG_OBJECT;
            objects[slot] = value;
        } else {
            insertNewObject(name, hash, value, hasDot);
        }
    }

    private int insertNewNumber(String key, int hash, double value, boolean hasDot) {
        int slot = allocateSlot(key, hash);
        tags[slot] = TAG_NUMBER;
        numbers[slot] = value;
        objects[slot] = null;
        liveCount++;
        if (hasDot) indexDottedKey(key);
        return slot;
    }

    private int insertNewObject(String key, int hash, MolangValue value, boolean hasDot) {
        int slot = allocateSlot(key, hash);
        tags[slot] = TAG_OBJECT;
        objects[slot] = value;
        if (value instanceof MolangValue.StructValue) structCount++;
        liveCount++;
        if (hasDot) indexDottedKey(key);
        return slot;
    }

    private int allocateSlot(String key, int hash) {
        layoutToken = new Object();
        if (keysShared) unshareKeys();
        if (slotCount >= keys.length) {
            growSlotArrays();
        }
        if ((usedTableSlots + 1) * 3 >= table.length * 2) {
            rehashTable(liveCount * 2 >= table.length ? table.length * 2 : table.length);
        }
        int slot = slotCount++;
        keys[slot] = key;
        keyHashes[slot] = hash;
        int[] tbl = this.table;
        int mask = tbl.length - 1;
        int idx = hash & mask;
        while (true) {
            int entry = tbl[idx];
            if (entry <= 0) {
                if (entry == 0) usedTableSlots++;
                tbl[idx] = slot + 1;
                return slot;
            }
            idx = (idx + 1) & mask;
        }
    }

    private void removeKey(String key, int hash, boolean hasDot) {
        cachedFrozen = null;
        int slot = findSlot(key, hash);
        if (slot < 0 || tags[slot] == TAG_EMPTY) return;
        if (tags[slot] == TAG_OBJECT && objects[slot] instanceof MolangValue.StructValue) {
            structCount--;
        }
        tags[slot] = TAG_EMPTY;
        objects[slot] = null;
        liveCount--;
        if (hasDot && dottedIndex != null) {
            unshareDotted();
            dottedIndex.unindex(key);
        }
    }

    private void removeDottedChildren(String prefix, ScriptBudget budget) {
        cachedFrozen = null;
        if (dottedIndex == null || !dottedIndex.hasPrefix(prefix)) return;
        unshareDotted();
        Set<String> children = dottedIndex.removePrefix(prefix);
        if (children == null) return;
        for (String child : children) {
            budget.step();
            removeKeyNoUnindex(child, mixHash(child));
        }
    }

    private void removeKeyNoUnindex(String key, int hash) {
        int slot = findSlot(key, hash);
        if (slot < 0 || tags[slot] == TAG_EMPTY) return;
        if (tags[slot] == TAG_OBJECT && objects[slot] instanceof MolangValue.StructValue) {
            structCount--;
        }
        tags[slot] = TAG_EMPTY;
        objects[slot] = null;
        liveCount--;
    }

    private void unshareKeys() {
        keys = keys.clone();
        keyHashes = keyHashes.clone();
        table = table.clone();
        keysShared = false;
    }

    private void indexDottedKey(String key) {
        if (dottedIndex == null) {
            dottedIndex = new DottedIndex();
            dottedShared = false;
        } else if (dottedShared) {
            unshareDotted();
        }
        dottedIndex.index(key);
    }

    private void unshareDotted() {
        if (dottedShared && dottedIndex != null) {
            dottedIndex = dottedIndex.copy();
            dottedShared = false;
        }
    }

    private void growSlotArrays() {
        if (liveCount < slotCount && (liveCount * 2 < slotCount || keys.length >= MAX_CAPACITY)) {
            compactSlots();
            return;
        }
        int newCap = Math.min(MAX_CAPACITY, Math.max(8, keys.length * 2));
        if (newCap <= keys.length) {
            compactSlots();
            return;
        }
        keys = Arrays.copyOf(keys, newCap);
        keyHashes = Arrays.copyOf(keyHashes, newCap);
        tags = Arrays.copyOf(tags, newCap);
        numbers = Arrays.copyOf(numbers, newCap);
        objects = Arrays.copyOf(objects, newCap);
    }

    private void compactSlots() {
        compactToken = new Object();
        int write = 0;
        for (int read = 0; read < slotCount; read++) {
            byte tag = tags[read];
            if (tag == TAG_EMPTY) continue;
            if (write != read) {
                keys[write] = keys[read];
                keyHashes[write] = keyHashes[read];
                tags[write] = tag;
                numbers[write] = numbers[read];
                objects[write] = objects[read];
                keys[read] = null;
                tags[read] = TAG_EMPTY;
                objects[read] = null;
            }
            write++;
        }
        slotCount = write;
        rehashTable(table.length);
    }

    private void rehashTable(int newTableLen) {
        int len = Math.max(16, nextPowerOfTwo(newTableLen));
        int[] next = new int[len];
        int mask = len - 1;
        int used = 0;
        for (int slot = 0; slot < slotCount; slot++) {
            if (keys[slot] == null) continue;
            int idx = keyHashes[slot] & mask;
            while (next[idx] != 0) idx = (idx + 1) & mask;
            next[idx] = slot + 1;
            used++;
        }
        this.table = next;
        this.usedTableSlots = used;
    }

    Map<String, Double> asFrozenNumericView() {
        if (liveCount == 0) return Map.of();
        return new NumericView(this.frozen ? this : this.freezeCopy());
    }

    /** Zero-copy immutable {@code Map<String, Double>} view over a frozen {@link VarStore}. */
    static final class NumericView extends AbstractMap<String, Double> {
        private final VarStore store;

        NumericView(VarStore store) {
            this.store = store;
        }

        @Override
        public int size() {
            return store.liveCount;
        }

        @Override
        public boolean isEmpty() {
            return store.liveCount == 0;
        }

        @Override
        public boolean containsKey(Object key) {
            if (!(key instanceof String s)) return false;
            int slot = store.findSlot(s, mixHash(s));
            return slot >= 0 && store.tags[slot] != TAG_EMPTY;
        }

        @Override
        public Double get(Object key) {
            if (!(key instanceof String s)) return null;
            int slot = store.findSlot(s, mixHash(s));
            if (slot < 0) return null;
            byte tag = store.tags[slot];
            if (tag == TAG_NUMBER) return store.numbers[slot];
            return tag == TAG_OBJECT ? store.objects[slot].number() : null;
        }

        @Override
        public Set<Entry<String, Double>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public int size() {
                    return store.liveCount;
                }

                @Override
                public Iterator<Entry<String, Double>> iterator() {
                    return new Iterator<>() {
                        private int idx = advance(0);

                        private int advance(int from) {
                            int sc = store.slotCount;
                            byte[] t = store.tags;
                            while (from < sc && t[from] == TAG_EMPTY) from++;
                            return from;
                        }

                        @Override
                        public boolean hasNext() {
                            return idx < store.slotCount;
                        }

                        @Override
                        public Entry<String, Double> next() {
                            if (idx >= store.slotCount) throw new NoSuchElementException();
                            int i = idx;
                            idx = advance(i + 1);
                            double v = store.tags[i] == TAG_NUMBER ? store.numbers[i] : store.objects[i].number();
                            return Map.entry(store.keys[i], v);
                        }
                    };
                }
            };
        }

        @Override public Double put(String key, Double value) { throw new UnsupportedOperationException(); }
        @Override public Double remove(Object key) { throw new UnsupportedOperationException(); }
        @Override public void putAll(Map<? extends String, ? extends Double> m) { throw new UnsupportedOperationException(); }
        @Override public void clear() { throw new UnsupportedOperationException(); }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    Map<String, Double> toNumericMap() {
        if (liveCount == 0) return Map.of();
        Map.Entry<String, Double>[] entries = new Map.Entry[liveCount];
        int out = 0;
        for (int i = 0; i < slotCount; i++) {
            byte tag = tags[i];
            if (tag == TAG_EMPTY) continue;
            double v = tag == TAG_NUMBER ? numbers[i] : objects[i].number();
            entries[out++] = Map.entry(keys[i], v);
        }
        return Map.ofEntries(entries);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    Map<String, MolangValue> toTypedMap() {
        if (liveCount == 0) return Map.of();
        Map.Entry<String, MolangValue>[] entries = new Map.Entry[liveCount];
        int out = 0;
        for (int i = 0; i < slotCount; i++) {
            byte tag = tags[i];
            if (tag == TAG_EMPTY) continue;
            MolangValue v = tag == TAG_NUMBER ? MolangValue.number(numbers[i]) : objects[i];
            entries[out++] = Map.entry(keys[i], v);
        }
        return Map.ofEntries(entries);
    }

    private static int nextPowerOfTwo(int v) {
        int n = Integer.highestOneBit(Math.max(1, v - 1)) << 1;
        return n > 0 ? n : 1 << 30;
    }

    private static final class DottedIndex {
        private final Map<String, Set<String>> byPrefix;

        DottedIndex() {
            this.byPrefix = new HashMap<>();
        }

        private DottedIndex(Map<String, Set<String>> byPrefix) {
            this.byPrefix = byPrefix;
        }

        DottedIndex copy() {
            Map<String, Set<String>> cloned = new HashMap<>(Math.max(4, byPrefix.size() * 2));
            byPrefix.forEach((k, v) -> cloned.put(k, new HashSet<>(v)));
            return new DottedIndex(cloned);
        }

        boolean hasPrefix(String prefix) {
            return byPrefix.containsKey(prefix);
        }

        void index(String key) {
            for (int dot = key.lastIndexOf('.'); dot >= 0; dot = key.lastIndexOf('.', dot - 1)) {
                byPrefix.computeIfAbsent(key.substring(0, dot), k -> new HashSet<>()).add(key);
            }
        }

        void unindex(String key) {
            for (int dot = key.lastIndexOf('.'); dot >= 0; dot = key.lastIndexOf('.', dot - 1)) {
                String prefix = key.substring(0, dot);
                Set<String> set = byPrefix.get(prefix);
                if (set != null) {
                    set.remove(key);
                    if (set.isEmpty()) byPrefix.remove(prefix);
                }
            }
        }

        Set<String> removePrefix(String prefix) {
            Set<String> children = byPrefix.remove(prefix);
            if (children == null) return null;
            int prefixLen = prefix.length();
            for (String child : children) {
                for (int dot = child.lastIndexOf('.'); dot >= 0; dot = child.lastIndexOf('.', dot - 1)) {
                    if (dot == prefixLen) continue;
                    String other = child.substring(0, dot);
                    Set<String> set = byPrefix.get(other);
                    if (set != null) {
                        set.remove(child);
                        if (set.isEmpty()) byPrefix.remove(other);
                    }
                }
            }
            return children;
        }
    }
}
