package dev.spm.core.lua;

import dev.spm.core.lua.LuaException.Reason;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Bounded, cycle-safe JSON serializer and parser for the sandboxed Lua VM.
 * Charges every node and character against the VM's {@link LuaBudget} and enforces hard depth and
 * output-size caps so untrusted scripts cannot trigger stack overflow or OOM.
 */
final class LuaJson {
    static final int MAX_DEPTH = 32;
    static final int MAX_OUTPUT_CHARS = 256 * 1024;
    static final int MAX_INPUT_CHARS = 256 * 1024;

    private LuaJson() { }

    static boolean isSerializable(LuaValue value) {
        return isSerializable(value, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean isSerializable(LuaValue value, int depth, Set<LuaTable> visiting) {
        if (depth > MAX_DEPTH) return false;
        if (value == null || value == LuaValue.NIL || value instanceof LuaValue.Bool || value instanceof LuaValue.Str) {
            return true;
        }
        if (value instanceof LuaValue.Num n) {
            return Double.isFinite(n.value());
        }
        if (value instanceof LuaTable t) {
            if (!visiting.add(t)) return false;
            try {
                for (var entry : t.snapshotEntries()) {
                    LuaValue k = entry.getKey();
                    if (!(k instanceof LuaValue.Str || k instanceof LuaValue.Num)) return false;
                    if (!isSerializable(entry.getValue(), depth + 1, visiting)) return false;
                }
                return true;
            } finally {
                visiting.remove(t);
            }
        }
        return false;
    }

    static String toJson(LuaVm vm, LuaValue value) {
        StringBuilder sb = new StringBuilder();
        Set<LuaTable> visiting = Collections.newSetFromMap(new IdentityHashMap<>());
        writeValue(vm.budget(), value, sb, 0, visiting);
        return sb.toString();
    }

    private static void writeValue(LuaBudget budget, LuaValue value, StringBuilder sb, int depth, Set<LuaTable> visiting) {
        budget.step();
        if (depth > MAX_DEPTH) {
            throw new LuaException(Reason.RUNTIME, "JSON nesting depth exceeded (" + MAX_DEPTH + ")");
        }
        if (value == null || value == LuaValue.NIL) {
            appendChecked(sb, "null");
            return;
        }
        if (value instanceof LuaValue.Bool b) {
            appendChecked(sb, b.value() ? "true" : "false");
            return;
        }
        if (value instanceof LuaValue.Num n) {
            double d = n.value();
            if (!Double.isFinite(d)) {
                throw new LuaException(Reason.RUNTIME, "cannot serialize non-finite number to JSON");
            }
            if (d == Math.rint(d) && Math.abs(d) <= 9007199254740992.0) {
                appendChecked(sb, Long.toString((long) d));
            } else {
                appendChecked(sb, Double.toString(d));
            }
            return;
        }
        if (value instanceof LuaValue.Str s) {
            writeEscapedString(sb, s.value());
            return;
        }
        if (value instanceof LuaTable t) {
            if (!visiting.add(t)) {
                throw new LuaException(Reason.RUNTIME, "circular table reference in JSON serialization");
            }
            try {
                int arrayLen = detectContiguousArrayLength(t, budget);
                if (arrayLen > 0) {
                    appendChecked(sb, "[");
                    for (int i = 1; i <= arrayLen; i++) {
                        if (i > 1) appendChecked(sb, ",");
                        writeValue(budget, t.rawGet(LuaValue.of((long) i)), sb, depth + 1, visiting);
                    }
                    appendChecked(sb, "]");
                } else {
                    appendChecked(sb, "{");
                    boolean first = true;
                    for (var entry : t.snapshotEntries()) {
                        budget.step();
                        LuaValue k = entry.getKey();
                        if (!first) appendChecked(sb, ",");
                        first = false;
                        String keyStr;
                        if (k instanceof LuaValue.Str ks) {
                            keyStr = ks.value();
                        } else if (k instanceof LuaValue.Num kn && Double.isFinite(kn.value())) {
                            keyStr = LuaValues.formatNumber(kn.value());
                        } else {
                            throw new LuaException(Reason.RUNTIME, "unsupported JSON object key type: " + k.typeName());
                        }
                        writeEscapedString(sb, keyStr);
                        appendChecked(sb, ":");
                        writeValue(budget, entry.getValue(), sb, depth + 1, visiting);
                    }
                    appendChecked(sb, "}");
                }
            } finally {
                visiting.remove(t);
            }
            return;
        }
        throw new LuaException(Reason.RUNTIME, "cannot serialize value of type '" + value.typeName() + "' to JSON");
    }

    private static int detectContiguousArrayLength(LuaTable t, LuaBudget budget) {
        int count = 0;
        int maxIdx = 0;
        for (var entry : t.snapshotEntries()) {
            budget.step();
            LuaValue k = entry.getKey();
            if (!(k instanceof LuaValue.Num n)) return 0;
            double d = n.value();
            if (!Double.isFinite(d) || d < 1.0 || d != Math.floor(d) || d > 100_000.0) return 0;
            int idx = (int) d;
            if (idx > maxIdx) maxIdx = idx;
            count++;
        }
        return (count > 0 && count == maxIdx) ? count : 0;
    }

    private static void writeEscapedString(StringBuilder sb, String s) {
        appendChecked(sb, "\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> appendChecked(sb, "\\\"");
                case '\\' -> appendChecked(sb, "\\\\");
                case '\b' -> appendChecked(sb, "\\b");
                case '\f' -> appendChecked(sb, "\\f");
                case '\n' -> appendChecked(sb, "\\n");
                case '\r' -> appendChecked(sb, "\\r");
                case '\t' -> appendChecked(sb, "\\t");
                default -> {
                    if (c < 0x20) {
                        appendChecked(sb, String.format("\\u%04x", (int) c));
                    } else {
                        if (sb.length() + 1 > MAX_OUTPUT_CHARS) {
                            throw new LuaException(Reason.MEMORY, "JSON output exceeds maximum length");
                        }
                        sb.append(c);
                    }
                }
            }
        }
        appendChecked(sb, "\"");
    }

    private static void appendChecked(StringBuilder sb, String text) {
        if (sb.length() + text.length() > MAX_OUTPUT_CHARS) {
            throw new LuaException(Reason.MEMORY, "JSON output exceeds maximum length");
        }
        sb.append(text);
    }

    static LuaValue parseJson(LuaVm vm, String text) {
        if (text == null) return LuaValue.NIL;
        if (text.length() > MAX_INPUT_CHARS) {
            throw new LuaException(Reason.MEMORY, "JSON input exceeds maximum length");
        }
        Parser parser = new Parser(vm.budget(), text);
        LuaValue result = parser.parseValue(0);
        parser.skipWs();
        if (parser.pos < parser.len) {
            throw new LuaException(Reason.RUNTIME, "trailing characters in JSON at offset " + parser.pos);
        }
        return result;
    }

    private static final class Parser {
        private final LuaBudget budget;
        private final String s;
        private final int len;
        int pos;

        Parser(LuaBudget budget, String s) {
            this.budget = budget;
            this.s = s;
            this.len = s.length();
        }

        void skipWs() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
                else break;
            }
        }

        LuaValue parseValue(int depth) {
            budget.step();
            if (depth > MAX_DEPTH) {
                throw new LuaException(Reason.RUNTIME, "JSON nesting depth exceeded (" + MAX_DEPTH + ")");
            }
            skipWs();
            if (pos >= len) throw new LuaException(Reason.RUNTIME, "unexpected end of JSON input");
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> LuaValue.of(parseString());
                case 't' -> parseLiteral("true", LuaValue.TRUE);
                case 'f' -> parseLiteral("false", LuaValue.FALSE);
                case 'n' -> parseLiteral("null", LuaValue.NIL);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) yield parseNumber();
                    throw new LuaException(Reason.RUNTIME, "unexpected character '" + c + "' in JSON at offset " + pos);
                }
            };
        }

        private LuaValue parseObject(int depth) {
            pos++; // '{'
            LuaTable tbl = new LuaTable(budget);
            skipWs();
            if (pos < len && s.charAt(pos) == '}') {
                pos++;
                return tbl;
            }
            while (true) {
                budget.step();
                skipWs();
                if (pos >= len || s.charAt(pos) != '"') {
                    throw new LuaException(Reason.RUNTIME, "expected string key in JSON object at offset " + pos);
                }
                String key = parseString();
                skipWs();
                if (pos >= len || s.charAt(pos) != ':') {
                    throw new LuaException(Reason.RUNTIME, "expected ':' in JSON object at offset " + pos);
                }
                pos++;
                LuaValue val = parseValue(depth + 1);
                if (val != LuaValue.NIL) {
                    tbl.rawSet(key, val);
                }
                skipWs();
                if (pos >= len) throw new LuaException(Reason.RUNTIME, "unterminated JSON object");
                char next = s.charAt(pos++);
                if (next == '}') return tbl;
                if (next != ',') {
                    throw new LuaException(Reason.RUNTIME, "expected ',' or '}' in JSON object at offset " + (pos - 1));
                }
            }
        }

        private LuaValue parseArray(int depth) {
            pos++; // '['
            LuaTable tbl = new LuaTable(budget);
            skipWs();
            if (pos < len && s.charAt(pos) == ']') {
                pos++;
                return tbl;
            }
            int idx = 1;
            while (true) {
                budget.step();
                LuaValue val = parseValue(depth + 1);
                tbl.rawSet(LuaValue.of((long) idx++), val);
                skipWs();
                if (pos >= len) throw new LuaException(Reason.RUNTIME, "unterminated JSON array");
                char next = s.charAt(pos++);
                if (next == ']') return tbl;
                if (next != ',') {
                    throw new LuaException(Reason.RUNTIME, "expected ',' or ']' in JSON array at offset " + (pos - 1));
                }
            }
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= len) throw new LuaException(Reason.RUNTIME, "unterminated JSON escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"', '\\', '/' -> sb.append(e);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > len) throw new LuaException(Reason.RUNTIME, "incomplete JSON unicode escape");
                            int code = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                        }
                        default -> throw new LuaException(Reason.RUNTIME, "invalid JSON escape '\\" + e + "'");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new LuaException(Reason.RUNTIME, "unterminated JSON string");
        }

        private LuaValue parseLiteral(String expected, LuaValue result) {
            if (!s.startsWith(expected, pos)) {
                throw new LuaException(Reason.RUNTIME, "invalid JSON token at offset " + pos);
            }
            pos += expected.length();
            return result;
        }

        private LuaValue parseNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            while (pos < len && Character.isDigit(s.charAt(pos))) pos++;
            if (pos < len && s.charAt(pos) == '.') {
                pos++;
                while (pos < len && Character.isDigit(s.charAt(pos))) pos++;
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                while (pos < len && Character.isDigit(s.charAt(pos))) pos++;
            }
            String token = s.substring(start, pos);
            try {
                double d = Double.parseDouble(token);
                if (!Double.isFinite(d)) throw new LuaException(Reason.RUNTIME, "non-finite JSON number: " + token);
                return LuaValue.of(d);
            } catch (NumberFormatException ex) {
                throw new LuaException(Reason.RUNTIME, "invalid JSON number: " + token);
            }
        }
    }
}
