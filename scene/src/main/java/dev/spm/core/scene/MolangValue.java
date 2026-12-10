package dev.spm.core.scene;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Immutable, bounded script values; absence is distinct from numeric zero. */
public sealed interface MolangValue permits MolangValue.NumberValue, MolangValue.BooleanValue, MolangValue.TextValue,
        MolangValue.StructValue, MolangValue.RangeValue, MolangValue.Missing {
    static NumberValue number(double value) {
        if (value == 0.0 && Double.doubleToRawLongBits(value) == 0L) return NumberValue.ZERO;
        if (value == 1.0) return NumberValue.ONE;
        return new NumberValue(value);
    }
    static BooleanValue bool(boolean value) { return value ? BooleanValue.TRUE : BooleanValue.FALSE; }
    static TextValue text(String value) { return new TextValue(value); }
    static StructValue struct(Map<String, MolangValue> fields) { return new StructValue(fields); }
    static Missing missing() { return Missing.INSTANCE; }

    /**
     * Builds a lazily represented inclusive integer range, the only collection value in this subset.
     *
     * <p>Endpoints are floored to integers (the same rule {@code loop} applies to its count) and the
     * stride is floored too, so the iterated sequence is always integral. The range is stored as
     * {@code (start, step, count)} and never expanded: a {@code 0..1000000000} literal allocates one
     * small object and iteration stops on the {@link ScriptBudget}, so an oversized range cannot
     * exhaust memory.
     *
     * <p>{@code step} 0 or a stride pointing away from the end leaves {@code count == 0} (empty).
     * A range is a collection, not a number: consuming it anywhere except as a {@code for_each}
     * source is rejected by {@link #number()} and {@link #truth()}.
     */
    static RangeValue range(double start, double end, double step) {
        double from = Math.floor(start);
        double to = Math.floor(end);
        double stride = Math.floor(step);
        long count;
        if (stride == 0) count = 0;
        else if (stride > 0) count = to < from ? 0 : boundedCount((to - from) / stride + 1);
        else count = from < to ? 0 : boundedCount((from - to) / (-stride) + 1);
        return new RangeValue(from, stride, count);
    }

    private static long boundedCount(double count) {
        return count >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) count;
    }

    /** Numeric coercion at a numeric consumer; text and structures coerce to one. */
    default double number() {
        if (this instanceof NumberValue value) return value.value();
        if (this instanceof BooleanValue value) return value.value() ? 1 : 0;
        return this == Missing.INSTANCE ? 0 : 1;
    }

    default boolean truth() {
        if (this instanceof NumberValue value) return value.value() != 0;
        if (this instanceof BooleanValue value) return value.value();
        return this != Missing.INSTANCE;
    }

    /** Fast path for a single-segment, already-lowercase field name (no dot). */
    default MolangValue fieldLowercase(String key) {
        if (!(this instanceof StructValue structure)) return Missing.INSTANCE;
        Map<String, MolangValue> map = structure.fields();
        if (map instanceof SmallFieldMap small) return small.getLowercase(key);
        return map.getOrDefault(key, Missing.INSTANCE);
    }

    /** Fast numeric path for a single-segment, already-lowercase field name (no dot). */
    default double fieldLowercaseNumber(String key) {
        if (!(this instanceof StructValue structure)) return 0.0;
        Map<String, MolangValue> map = structure.fields();
        if (map instanceof SmallFieldMap small) return small.getLowercaseNumber(key);
        MolangValue v = map.get(key);
        return v != null ? v.number() : 0.0;
    }

    /** Resolves a case-insensitive dotted property path without creating mutable state. */
    default MolangValue field(String path) {
        Objects.requireNonNull(path);
        if (!(this instanceof StructValue structure)) return Missing.INSTANCE;
        int dot = path.indexOf('.');
        if (dot < 0) {
            String key = isLowerCase(path) ? path : path.toLowerCase(Locale.ROOT);
            Map<String, MolangValue> map = structure.fields();
            if (map instanceof SmallFieldMap small) return small.getLowercase(key);
            return map.getOrDefault(key, Missing.INSTANCE);
        }
        MolangValue current = this;
        String normalized = isLowerCase(path) ? path : path.toLowerCase(Locale.ROOT);
        int start = 0;
        while (true) {
            if (!(current instanceof StructValue s)) return Missing.INSTANCE;
            int end = normalized.indexOf('.', start);
            String name = end < 0 ? normalized.substring(start) : normalized.substring(start, end);
            Map<String, MolangValue> map = s.fields();
            current = map instanceof SmallFieldMap small ? small.getLowercase(name) : map.getOrDefault(name, Missing.INSTANCE);
            if (end < 0) return current;
            start = end + 1;
        }
    }

    private static boolean isLowerCase(String s) {
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') return false;
            if (c > 127 && Character.isUpperCase(c)) return false;
        }
        return true;
    }

    record NumberValue(double value) implements MolangValue {
        static final NumberValue ZERO = new NumberValue(0.0);
        static final NumberValue ONE = new NumberValue(1.0);
        public NumberValue {
            if (!Double.isFinite(value)) throw new IllegalArgumentException("Molang numbers must be finite");
        }
    }

    record BooleanValue(boolean value) implements MolangValue {
        static final BooleanValue TRUE = new BooleanValue(true);
        static final BooleanValue FALSE = new BooleanValue(false);
    }

    record TextValue(String value) implements MolangValue {
        public TextValue {
            Objects.requireNonNull(value);
            if (value.length() > 65_536) throw new IllegalArgumentException("Molang text exceeds 65536 characters");
        }
    }

    record StructValue(Map<String, MolangValue> fields) implements MolangValue {
        public StructValue {
            Objects.requireNonNull(fields);
            if (fields instanceof SmallFieldMap) {
                // Already immutable, lowercase-normalized, duplicate-free, depth/size validated.
            } else {
                int size = fields.size();
                if (size > 4096) throw new IllegalArgumentException("Molang structure exceeds 4096 fields");
                if (size == 0) {
                    fields = Map.of();
                } else if (size <= SmallFieldMap.MAX_SMALL_SIZE) {
                    String[] keys = new String[size];
                    MolangValue[] vals = new MolangValue[size];
                    int idx = 0;
                    boolean hasNested = false;
                    for (var entry : fields.entrySet()) {
                        String rawName = Objects.requireNonNull(entry.getKey());
                        String key = isLowerCase(rawName) ? rawName : rawName.toLowerCase(Locale.ROOT);
                        MolangValue val = Objects.requireNonNull(entry.getValue());
                        for (int j = 0; j < idx; j++) {
                            if (keys[j].equals(key)) {
                                throw new IllegalArgumentException("Duplicate case-insensitive Molang field: " + rawName);
                            }
                        }
                        keys[idx] = key;
                        vals[idx] = val;
                        idx++;
                        if (val instanceof StructValue) hasNested = true;
                    }
                    SmallFieldMap small = SmallFieldMap.fromNormalized(keys, vals, !hasNested);
                    if (hasNested) validateStructure(small);
                    fields = small;
                } else {
                    Map<String, MolangValue> normalized = new HashMap<>(size * 2);
                    boolean hasNested = false;
                    for (var entry : fields.entrySet()) {
                        String rawName = Objects.requireNonNull(entry.getKey());
                        String key = isLowerCase(rawName) ? rawName : rawName.toLowerCase(Locale.ROOT);
                        MolangValue val = Objects.requireNonNull(entry.getValue());
                        if (normalized.putIfAbsent(key, val) != null) {
                            throw new IllegalArgumentException("Duplicate case-insensitive Molang field: " + rawName);
                        }
                        if (val instanceof StructValue) hasNested = true;
                    }
                    if (hasNested) validateStructure(normalized);
                    fields = Map.copyOf(normalized);
                }
            }
        }
    }

    /**
     * A bounded, lazily represented inclusive integer range: {@code count} elements starting at
     * {@code start}, advancing by {@code step}. One instance covers any range size, so
     * {@code for_each} never materializes a list.
     *
     * <p>Only a {@code for_each} source consumes this value. Numeric and truth coercions throw
     * {@code UNSUPPORTED} with a message naming {@code for_each} instead of degrading to
     * {@code 1}/{@code 0}, so a misplaced range is a visible authoring error rather than a silent
     * constant.
     *
     * @param start first element, an integer value
     * @param step  stride, an integer value; its sign is the iteration direction
     * @param count number of elements, never negative
     */
    record RangeValue(double start, double step, long count) implements MolangValue {
        public RangeValue {
            if (!Double.isFinite(start) || !Double.isFinite(step)) {
                throw new IllegalArgumentException("Molang ranges must be finite");
            }
            if (count < 0) throw new IllegalArgumentException("Molang range count must be nonnegative");
        }

        /** The {@code index}-th element; callers stay below {@link #count()}. */
        double valueAt(long index) {
            if (index < 0 || index >= count) throw new IllegalArgumentException("Range index out of bounds: " + index);
            return MolangContext.finite(start + step * index);
        }

        @Override public double number() { throw rangeMisuse(); }

        @Override public boolean truth() { throw rangeMisuse(); }

        private static MolangException rangeMisuse() {
            return new MolangException(MolangException.Reason.UNSUPPORTED,
                    "A range value (a..b) is only valid as the for_each iteration source");
        }
    }

    enum Missing implements MolangValue { INSTANCE }

    private static void validateStructure(Map<String, MolangValue> root) {
        record Pending(Map<String, MolangValue> fields, int depth) { }
        ArrayDeque<Pending> pending = new ArrayDeque<>();
        pending.push(new Pending(root, 1));
        int totalFields = 0;
        while (!pending.isEmpty()) {
            Pending current = pending.pop();
            if (current.depth() > 32) throw new IllegalArgumentException("Molang structure exceeds depth 32");
            totalFields += current.fields().size();
            if (totalFields > 4096) throw new IllegalArgumentException("Molang structure exceeds 4096 total fields");
            for (MolangValue value : current.fields().values()) {
                if (value instanceof StructValue structure) {
                    pending.push(new Pending(structure.fields(), current.depth() + 1));
                }
            }
        }
    }
}
