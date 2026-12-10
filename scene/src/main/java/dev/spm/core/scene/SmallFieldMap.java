package dev.spm.core.scene;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * Compact immutable map for small Molang structs (up to {@value #MAX_SMALL_SIZE} fields, e.g.
 * vec3 {@code {x,y,z}} and quaternion {@code {w,x,y,z}}).
 *
 * <p>Keys are pre-validated lowercase, non-null and unique. Single-field updates reuse the
 * immutable {@code keys} array and allocate only one small {@code MolangValue[]} instead of
 * copying through multiple {@code HashMap}s and {@code Map.copyOf}.</p>
 */
final class SmallFieldMap extends AbstractMap<String, MolangValue> {
    static final int MAX_SMALL_SIZE = 16;

    final String[] keys;
    final MolangValue[] values;
    final boolean flat;

    SmallFieldMap(String[] keys, MolangValue[] values, boolean flat) {
        this.keys = keys;
        this.values = values;
        this.flat = flat;
    }

    static String internField(String s) {
        if (s.length() == 1) {
            return switch (s.charAt(0)) {
                case 'x' -> "x";
                case 'y' -> "y";
                case 'z' -> "z";
                case 'w' -> "w";
                case 'r' -> "r";
                case 'g' -> "g";
                case 'b' -> "b";
                case 'a' -> "a";
                default -> s;
            };
        }
        return s;
    }

    static SmallFieldMap fromNormalized(String[] keys, MolangValue[] values, boolean flat) {
        for (int i = 0; i < keys.length; i++) keys[i] = internField(keys[i]);
        return new SmallFieldMap(keys, values, flat);
    }

    MolangValue getLowercase(String key) {
        String[] k = this.keys;
        for (int i = 0; i < k.length; i++) {
            String ki = k[i];
            if (ki == key || ki.equals(key)) return this.values[i];
        }
        return MolangValue.Missing.INSTANCE;
    }

    double getLowercaseNumber(String key) {
        String[] k = this.keys;
        int n = k.length;
        if (n >= 1 && k[0] == key) {
            MolangValue v = this.values[0];
            return v instanceof MolangValue.NumberValue nv ? nv.value() : v.number();
        }
        if (n >= 2 && k[1] == key) {
            MolangValue v = this.values[1];
            return v instanceof MolangValue.NumberValue nv ? nv.value() : v.number();
        }
        if (n >= 3 && k[2] == key) {
            MolangValue v = this.values[2];
            return v instanceof MolangValue.NumberValue nv ? nv.value() : v.number();
        }
        if (n >= 4 && k[3] == key) {
            MolangValue v = this.values[3];
            return v instanceof MolangValue.NumberValue nv ? nv.value() : v.number();
        }
        for (int i = 0; i < n; i++) {
            String ki = k[i];
            if (ki == key || ki.equals(key)) {
                MolangValue v = this.values[i];
                return v instanceof MolangValue.NumberValue nv ? nv.value() : v.number();
            }
        }
        return 0.0;
    }

    /**
     * Returns an updated {@code SmallFieldMap} for a flat scalar/text/bool/missing write, or
     * {@code null} when the result exceeds {@link #MAX_SMALL_SIZE} or introduces a nested struct
     * (caller falls back to the general validated {@link MolangValue#struct(Map)} path).
     */
    SmallFieldMap withFlatLowercase(String lowercaseKey, MolangValue value) {
        if (value instanceof MolangValue.StructValue) return null;
        String[] k = this.keys;
        int n = k.length;
        for (int i = 0; i < n; i++) {
            String ki = k[i];
            if (ki == lowercaseKey || ki.equals(lowercaseKey)) {
                if (value == MolangValue.Missing.INSTANCE) {
                    if (n == 1) return new SmallFieldMap(EMPTY_KEYS, EMPTY_VALUES, true);
                    String[] nk = new String[n - 1];
                    MolangValue[] nv = new MolangValue[n - 1];
                    System.arraycopy(k, 0, nk, 0, i);
                    System.arraycopy(k, i + 1, nk, i, n - 1 - i);
                    System.arraycopy(this.values, 0, nv, 0, i);
                    System.arraycopy(this.values, i + 1, nv, i, n - 1 - i);
                    boolean stillFlat = this.flat || isAllNonStruct(nv);
                    return new SmallFieldMap(nk, nv, stillFlat);
                }
                if (this.values[i] == value) return this;
                MolangValue[] nv = this.values.clone();
                nv[i] = value;
                boolean stillFlat = this.flat || isAllNonStruct(nv);
                return new SmallFieldMap(k, nv, stillFlat);
            }
        }
        if (value == MolangValue.Missing.INSTANCE) return this;
        if (!this.flat || n >= MAX_SMALL_SIZE) return null;
        String[] nk = Arrays.copyOf(k, n + 1);
        MolangValue[] nv = Arrays.copyOf(this.values, n + 1);
        nk[n] = internField(lowercaseKey);
        nv[n] = value;
        return new SmallFieldMap(nk, nv, this.flat);
    }

    private static boolean isAllNonStruct(MolangValue[] vals) {
        for (MolangValue v : vals) {
            if (v instanceof MolangValue.StructValue) return false;
        }
        return true;
    }

    private static final String[] EMPTY_KEYS = new String[0];
    private static final MolangValue[] EMPTY_VALUES = new MolangValue[0];

    @Override
    public int size() {
        return keys.length;
    }

    @Override
    public boolean containsKey(Object key) {
        if (!(key instanceof String s)) return false;
        for (String k : keys) {
            if (k.equals(s)) return true;
        }
        return false;
    }

    @Override
    public MolangValue get(Object key) {
        if (!(key instanceof String s)) return null;
        for (int i = 0; i < keys.length; i++) {
            if (keys[i].equals(s)) return values[i];
        }
        return null;
    }

    @Override
    public MolangValue getOrDefault(Object key, MolangValue defaultValue) {
        MolangValue v = get(key);
        return v != null ? v : defaultValue;
    }

    @Override
    public Set<Entry<String, MolangValue>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public int size() {
                return keys.length;
            }

            @Override
            public Iterator<Entry<String, MolangValue>> iterator() {
                return new Iterator<>() {
                    private int idx;

                    @Override
                    public boolean hasNext() {
                        return idx < keys.length;
                    }

                    @Override
                    public Entry<String, MolangValue> next() {
                        if (idx >= keys.length) throw new NoSuchElementException();
                        int i = idx++;
                        return new SimpleImmutableEntry<>(keys[i], values[i]);
                    }
                };
            }
        };
    }

    @Override
    public MolangValue put(String key, MolangValue value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public MolangValue remove(Object key) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException();
    }
}
