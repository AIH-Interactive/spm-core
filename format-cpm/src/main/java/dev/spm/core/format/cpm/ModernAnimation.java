package dev.spm.core.format.cpm;

import dev.spm.core.api.ModelDocument.*;
import java.util.*;

/**
 * Immutable Modern (tom5454 CPM) animation curves read back from
 * {@code ModelDocument.metadata().animations}. State and channel application stay in the host;
 * this class only owns parsing and curve evaluation.
 */
public final class ModernAnimation {
    private ModernAnimation() {}

    /** Number of synchronised/local parameters exposed by upstream {@code ParameterDetails}: one unsigned byte each. */
    public static final int PARAMETER_TABLE_SIZE = 256;
    /** Upstream {@code VanillaPose.DYNAMIC_DURATION_MUL}: a full parameter byte spans 1000 ms. */
    public static final int DYNAMIC_DURATION_MUL = 1000;

    public record Curve(String interpolation, float[] frames, boolean[] flags, boolean rotation) {
        public Curve {
            frames = frames == null ? null : frames.clone();
            flags = flags == null ? null : flags.clone();
        }
        public double evaluate(float step) {
            if (flags != null) {
                if (flags.length == 0) return 0;
                int index = (int) (step * flags.length);
                if (index < 0) index = 0;
                if (index >= flags.length) index = flags.length - 1;
                return flags[index] ? 1 : 0;
            }
            if (frames == null || frames.length == 0) return 0;
            return apply(frames, interpolation, step * frames.length, rotation);
        }
        @Override public float[] frames() { return frames == null ? null : frames.clone(); }
        @Override public boolean[] flags() { return flags == null ? null : flags.clone(); }
    }

    public record Channel(int id, String name, int cube, Curve curve) {}
    public record Animation(int trigger, int priority, int duration, boolean additive, List<Channel> channels) {
        public Animation { channels = List.copyOf(channels); }
    }
    public record Trigger(int id, String kind, String pose, String animationType, String stage, int stageId,
                          boolean looping, boolean layerControl, boolean bitMask, boolean parameterInterpolate,
                          boolean mustFinish, int parameter, int value, int gid) {}
    /**
     * Immutable animation registry. The two parameter tables are unsigned byte values (0..255);
     * tables shorter than 256 in the wire format (upstream default: two sync zeros, no local
     * defaults) are zero-padded to the fixed 256-entry snapshot.
     */
    public record Registry(List<Animation> animations, List<Trigger> triggers, int[] staged,
                           int blank, int reset, String profile,
                           int[] parameterDefaults, int[] localParameterDefaults) {
        public Registry {
            animations = List.copyOf(animations); triggers = List.copyOf(triggers);
            staged = staged.clone();
            parameterDefaults = normalizeDefaults(parameterDefaults, "parameterDefaults");
            localParameterDefaults = normalizeDefaults(localParameterDefaults, "localParameterDefaults");
        }
        /** Source-compatible constructor for callers with no parameter tables (zero defaults). */
        public Registry(List<Animation> animations, List<Trigger> triggers, int[] staged,
                        int blank, int reset, String profile) {
            this(animations, triggers, staged, blank, reset, profile, null, null);
        }
        @Override public int[] staged() { return staged.clone(); }
        @Override public int[] parameterDefaults() { return parameterDefaults.clone(); }
        @Override public int[] localParameterDefaults() { return localParameterDefaults.clone(); }

        /** Upstream {@code ParameterDetails.getDefaultParam}: unsigned byte, or 0 outside the table. */
        public int parameterDefault(int parameter) {
            return parameter >= 0 && parameter < parameterDefaults.length ? parameterDefaults[parameter] : 0;
        }
        public int localParameterDefault(int parameter) {
            return parameter >= 0 && parameter < localParameterDefaults.length ? localParameterDefaults[parameter] : 0;
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Registry r)) return false;
            return blank == r.blank && reset == r.reset && animations.equals(r.animations)
                    && triggers.equals(r.triggers) && Arrays.equals(staged, r.staged)
                    && Objects.equals(profile, r.profile)
                    && Arrays.equals(parameterDefaults, r.parameterDefaults)
                    && Arrays.equals(localParameterDefaults, r.localParameterDefaults);
        }
        @Override public int hashCode() {
            int result = Objects.hash(animations, triggers, blank, reset, profile);
            result = 31 * result + Arrays.hashCode(staged);
            result = 31 * result + Arrays.hashCode(parameterDefaults);
            result = 31 * result + Arrays.hashCode(localParameterDefaults);
            return result;
        }
        @Override public String toString() {
            return "Registry[animations=" + animations + ", triggers=" + triggers
                    + ", staged=" + Arrays.toString(staged) + ", blank=" + blank + ", reset=" + reset
                    + ", profile=" + profile + ", parameterDefaults=" + Arrays.toString(parameterDefaults)
                    + ", localParameterDefaults=" + Arrays.toString(localParameterDefaults) + "]";
        }
        private static int[] normalizeDefaults(int[] table, String name) {
            int[] normalized = new int[PARAMETER_TABLE_SIZE];
            if (table == null) return normalized;
            if (table.length > PARAMETER_TABLE_SIZE)
                throw new IllegalArgumentException(name + " length " + table.length
                        + " exceeds " + PARAMETER_TABLE_SIZE);
            for (int i = 0; i < table.length; i++) {
                int value = table[i];
                if (value < 0 || value > 255)
                    throw new IllegalArgumentException(name + "[" + i + "] is not an unsigned byte: " + value);
                normalized[i] = value;
            }
            return normalized;
        }
    }

    public static Registry parse(JsonObject root) {
        var animations = new ArrayList<Animation>();
        for (var raw : list(root, "animations")) {
            var a = object(raw);
            int trigger = number(a, "trigger"), priority = number(a, "priority"), duration = number(a, "duration");
            boolean additive = bool(a, "additive");
            var channels = new ArrayList<Channel>();
            for (var rawChannel : list(a, "channels")) {
                var c = object(rawChannel);
                String name = string(c, "name");
                int id = number(c, "id"), cube = number(c, "cube");
                String interp = c.get("interpolator") instanceof JsonString s ? s.value() : null;
                boolean rotation = name.equals("rotX") || name.equals("rotY") || name.equals("rotZ");
                var frames = list(c, "frames");
                float[] floats = null; boolean[] flags = null;
                if (!frames.isEmpty()) {
                    if (frames.get(0) instanceof JsonBoolean) {
                        flags = new boolean[frames.size()];
                        for (int i = 0; i < flags.length; i++) flags[i] = ((JsonBoolean) frames.get(i)).value();
                    } else {
                        floats = new float[frames.size()];
                        for (int i = 0; i < floats.length; i++) {
                            var v = frames.get(i);
                            if (!(v instanceof JsonNumber n)) throw new IllegalArgumentException("Expected numeric frame");
                            floats[i] = (float) n.value();
                            if (!Float.isFinite(floats[i])) throw new IllegalArgumentException("Non-finite frame");
                        }
                    }
                }
                channels.add(new Channel(id, name, cube, new Curve(interp, floats, flags, rotation)));
            }
            animations.add(new Animation(trigger, priority, duration, additive, channels));
        }
        var triggers = new ArrayList<Trigger>();
        for (var raw : list(root, "triggers")) {
            var t = object(raw);
            triggers.add(new Trigger(number(t, "id"), string(t, "kind"),
                    t.get("pose") instanceof JsonString s ? s.value() : null,
                    t.get("animationType") instanceof JsonString s ? s.value() : null,
                    t.get("stage") instanceof JsonString s ? s.value() : null,
                    t.get("stageId") instanceof JsonNumber n ? (int) n.value() : -1,
                    bool(t, "looping"), bool(t, "layerControl"), bool(t, "bitMask"), bool(t, "parameterInterpolate"),
                    bool(t, "mustFinish"), number(t, "parameter"), number(t, "value"), number(t, "gid")));
        }
        int[] staged = new int[list(root, "staged").size()];
        for (int i = 0; i < staged.length; i++) staged[i] = (int) ((JsonNumber) list(root, "staged").get(i)).value();
        String profile = root.get("profile") instanceof JsonString s ? s.value() : "";
        return new Registry(animations, triggers, staged, number(root, "blank"), number(root, "reset"), profile,
                parameterTable(root, "parameterDefaults"), parameterTable(root, "localParameterDefaults"));
    }

    /** Missing or non-array tables are the safe all-zero default; short arrays are zero-padded. */
    private static int[] parameterTable(JsonObject root, String key) {
        int[] table = new int[PARAMETER_TABLE_SIZE];
        if (!(root.get(key) instanceof JsonArray array)) return table;
        List<JsonValue> values = array.values();
        if (values.size() > PARAMETER_TABLE_SIZE)
            throw new IllegalArgumentException("Modern " + key + " length " + values.size()
                    + " exceeds " + PARAMETER_TABLE_SIZE);
        for (int i = 0; i < values.size(); i++) {
            if (!(values.get(i) instanceof JsonNumber n))
                throw new IllegalArgumentException("Modern " + key + "[" + i + "] is not numeric");
            double value = n.value();
            if (!Double.isFinite(value) || value != Math.rint(value) || value < 0 || value > 255)
                throw new IllegalArgumentException("Modern " + key + "[" + i + "] is not an unsigned byte: " + value);
            table[i] = (int) value;
        }
        return table;
    }

    /**
     * Upstream {@code AnimationTrigger.ValueTrigger.getTime} for one parameter.
     *
     * <p>{@code currentByte} is the unsigned byte currently held by the gesture data, or a value
     * outside 0..255 (conventionally -1) when no current value is available; the configured
     * default is then used instead. {@code prevByteOrNeg1} is the previous unsigned byte, or -1
     * when there is no usable previous buffer (absent, different length, or parameter out of
     * range). Interpolation only applies when requested, a previous value is valid, and
     * {@code timeMillisSinceLastReceive <= 50} (the inclusive upstream receive window); the
     * factor is that elapsed time divided by 50. The interpolation is the float lerp
     * {@code prev + t * (current - prev)} of {@code prev/256f} and {@code current/256f}; the
     * result is {@code (long) (value * 1000)} with float arithmetic and truncation, like upstream.
     */
    public static long valueLayerTime(int currentByte, int defaultValue, int prevByteOrNeg1,
                                      double timeMillisSinceLastReceive, boolean interpolate) {
        float value;
        if (currentByte >= 0 && currentByte <= 255) {
            value = currentByte / 256f;
            if (interpolate && prevByteOrNeg1 >= 0 && prevByteOrNeg1 <= 255
                    && timeMillisSinceLastReceive <= 50.0) {
                float previous = prevByteOrNeg1 / 256f;
                float delta = (float) timeMillisSinceLastReceive / 50f;
                value = previous + delta * (value - previous);
            }
        } else {
            value = (defaultValue & 255) / 256f;
        }
        return (long) (value * DYNAMIC_DURATION_MUL);
    }

    private static List<JsonValue> list(JsonObject obj, String key) {
        return obj.get(key) instanceof JsonArray a ? a.values() : List.of();
    }
    private static JsonObject object(JsonValue v) { return v instanceof JsonObject o ? o : new JsonObject(Map.of()); }
    private static int number(JsonObject o, String key) { return o.get(key) instanceof JsonNumber n ? (int) n.value() : 0; }
    private static boolean bool(JsonObject o, String key) { return o.get(key) instanceof JsonBoolean b && b.value(); }
    private static String string(JsonObject o, String key) { return o.get(key) instanceof JsonString s ? s.value() : ""; }

    private static final double FULL_ROT = 2 * Math.PI;

    /**
     * Upstream RotationInterpolator: unwrap successive samples onto one continuous 2π branch.
     * Only applied to rotation channels by their interpolator setup.
     */
    private static final class Unwrapper {
        final double fullRot; Double prev; double mul;
        Unwrapper(double fullRot) { this.fullRot = fullRot; }
        double apply(double value) {
            if (prev == null) { prev = value; return value; }
            double v1 = Math.abs(value - prev), v2 = Math.abs(fullRot - prev + value), v3 = Math.abs(fullRot + prev - value);
            prev = value;
            if (v1 < v2 && v1 < v3) return value + mul;
            if (v1 > v2 && v2 < v3) { mul += fullRot; return value + mul; }
            if (v1 > v3 && v2 > v3) { mul -= fullRot; return value + mul; }
            return value;
        }
    }

    public static double apply(float[] raw, String interpolation, double operand, boolean unwrapAngles) {
        int n = raw.length;
        if (n == 0) return 0;
        String interp = interpolation == null ? "POLY_LOOP" : interpolation;
        switch (interp) {
            case "NO_INTERPOLATE" -> { return raw[Math.abs((int) operand) % n]; }
            case "LINEAR_LOOP" -> {
                float[] v = unwrapAngles ? loopValues(raw) : raw;
                int frm = Math.abs((int) Math.floor(operand));
                double partial = operand - Math.floor(operand);
                return lerp(partial, v[frm % n], v[(frm + 1) % n]);
            }
            case "LINEAR_SINGLE" -> {
                float[] v = unwrapAngles ? singleValues(raw) : raw;
                double scaled = operand / n * (n - 1);
                int frm = Math.abs((int) Math.floor(scaled));
                double partial = scaled - Math.floor(scaled);
                return lerp(partial, v[Math.min(frm, n - 1)], v[Math.min(frm + 1, n - 1)]);
            }
            case "TRIG_LOOP" -> {
                float[] v = unwrapAngles ? loopValues(raw) : raw;
                int frm = Math.abs((int) Math.floor(operand));
                double partial = operand - Math.floor(operand);
                return trigInt(partial, v[frm % n], v[(frm + 1) % n]);
            }
            case "TRIG_SINGLE" -> {
                float[] v = unwrapAngles ? singleValues(raw) : raw;
                double scaled = operand / n * (n - 1);
                int frm = Math.abs((int) Math.floor(scaled));
                double partial = scaled - Math.floor(scaled);
                return trigInt(partial, v[Math.min(frm, n - 1)], v[Math.min(frm + 1, n - 1)]);
            }
            case "POLY_SINGLE" -> {
                int count = n + 2;
                double[] y = new double[count];
                Unwrapper u = unwrapAngles ? new Unwrapper(FULL_ROT) : null;
                for (int j = 0; j < count; j++) {
                    double value = raw[Math.max(0, Math.min(j - 1, n - 1))];
                    y[j] = u == null ? value : u.apply(value);
                }
                return spline(y, -1, operand);
            }
            case "POLY_LOOP", "POLY" -> {
                int count = n + 5;
                double[] y = new double[count];
                Unwrapper u = unwrapAngles ? new Unwrapper(FULL_ROT) : null;
                if (u != null) { u.apply(raw[0]); u.apply(raw[n - 1]); }
                for (int j = 0; j < count; j++) {
                    double value = raw[(j + n - 2) % n];
                    y[j] = u == null ? value : u.apply(value);
                }
                return spline(y, -2, operand);
            }
            default -> throw new IllegalArgumentException("Unknown Modern interpolator " + interp);
        }
    }

    private static float[] loopValues(float[] raw) {
        int n = raw.length;
        Unwrapper u = new Unwrapper(FULL_ROT);
        u.apply(raw[(n - 2 + n) % n]); u.apply(raw[(n - 1) % n]);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) out[i] = (float) u.apply(raw[i]);
        return out;
    }
    private static float[] singleValues(float[] raw) {
        Unwrapper u = new Unwrapper(FULL_ROT);
        float[] out = new float[raw.length];
        for (int i = 0; i < raw.length; i++) out[i] = (float) u.apply(raw[i]);
        return out;
    }
    private static double lerp(double partial, double prev, double current) { return prev + partial * (current - prev); }
    private static double trigInt(double partial, double prev, double current) {
        double w = Math.sin(partial * Math.PI / 2);
        return prev + w * (current - prev);
    }

    /**
     * Natural cubic spline through samples {@code y[j]} at {@code x[j] = offset + j}; second derivatives zero
     * at both ends, matching Apache Commons Math SplineInterpolator.interpolate used by the pinned upstream.
     */
    static double spline(double[] y, double offset, double operand) {
        int count = y.length;
        if (count == 0) return 0;
        if (count == 1) return y[0];
        double[] second = new double[count];
        if (count > 2) {
            int unknowns = count - 2;
            double[] diag = new double[unknowns], upper = new double[unknowns], lower = new double[unknowns], rhs = new double[unknowns];
            for (int i = 0; i < unknowns; i++) {
                lower[i] = 1; diag[i] = 4; upper[i] = 1;
                rhs[i] = 6 * (y[i + 2] - 2 * y[i + 1] + y[i]);
            }
            for (int i = 1; i < unknowns; i++) {
                double m = lower[i] / diag[i - 1];
                diag[i] -= m * upper[i - 1]; rhs[i] -= m * rhs[i - 1];
            }
            second[unknowns] = rhs[unknowns - 1] / diag[unknowns - 1];
            for (int i = unknowns - 2; i >= 0; i--) second[i + 1] = (rhs[i] - upper[i] * second[i + 2]) / diag[i];
        }
        // Knot i sits at offset + i. Compared against those knots directly: for the negative offsets a
        // shifted operand can round onto a knot, so candidate +/-1 is re-checked like a binary search.
        int interval;
        if (operand <= offset) interval = 0;
        else if (operand >= offset + count - 1) interval = count - 2;
        else {
            interval = (int) Math.floor(operand - offset);
            if (operand < offset + interval) interval--;
            else if (interval + 1 < count - 1 && operand >= offset + interval + 1) interval++;
            if (interval < 0) interval = 0;
            else if (interval > count - 2) interval = count - 2;
        }
        double t = operand - (offset + interval);
        double a = 1 - t, b = t;
        return a * y[interval] + b * y[interval + 1]
                + ((a * a * a - a) * second[interval] + (b * b * b - b) * second[interval + 1]) / 6.0;
    }
}
