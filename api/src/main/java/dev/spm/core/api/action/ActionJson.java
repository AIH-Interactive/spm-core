package dev.spm.core.api.action;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small strict RFC 8259 JSON reader used only by the action catalog.
 *
 * <p>The {@code api} module has no runtime dependencies, so it carries its own parser. It is
 * deliberately strict: no comments, no trailing commas, no duplicate object keys, no leading
 * zeros, no unescaped control characters, no trailing content and a bounded nesting depth.
 * Objects become insertion-ordered unmodifiable maps, arrays unmodifiable lists, integers
 * {@link Long}, other numbers {@link BigDecimal}, and {@code null} becomes {@link #NULL}.
 */
final class ActionJson {
    /** Marker for a JSON {@code null} so that map lookups can tell "absent" from "null". */
    static final Object NULL = new Object() {
        @Override
        public String toString() {
            return "null";
        }
    };

    static final int MAX_DEPTH = 32;

    private final String text;
    private int position;

    private ActionJson(String text) {
        this.text = text;
    }

    /**
     * Parses a complete JSON document.
     *
     * @param text the document text
     * @return the root value
     * @throws ActionCatalogException if the text is not exactly one valid JSON value
     */
    static Object parse(String text) {
        if (text == null) {
            throw new ActionCatalogException("action catalog JSON is null");
        }
        ActionJson reader = new ActionJson(text);
        reader.skipWhitespace();
        Object value = reader.readValue(0);
        reader.skipWhitespace();
        if (reader.position != text.length()) {
            throw reader.error("trailing content after the root value");
        }
        return value;
    }

    private Object readValue(int depth) {
        if (depth > MAX_DEPTH) {
            throw error("nesting deeper than " + MAX_DEPTH);
        }
        if (position >= text.length()) {
            throw error("unexpected end of input");
        }
        char c = text.charAt(position);
        switch (c) {
            case '{':
                return readObject(depth);
            case '[':
                return readArray(depth);
            case '"':
                return readString();
            case 't':
                expectLiteral("true");
                return Boolean.TRUE;
            case 'f':
                expectLiteral("false");
                return Boolean.FALSE;
            case 'n':
                expectLiteral("null");
                return NULL;
            default:
                if (c == '-' || (c >= '0' && c <= '9')) {
                    return readNumber();
                }
                throw error("unexpected character '" + printable(c) + "'");
        }
    }

    private Map<String, Object> readObject(int depth) {
        position++;
        Map<String, Object> result = new LinkedHashMap<>();
        skipWhitespace();
        if (peek() == '}') {
            position++;
            return Collections.unmodifiableMap(result);
        }
        while (true) {
            skipWhitespace();
            if (peek() != '"') {
                throw error("expected an object key string");
            }
            int keyStart = position;
            String key = readString();
            skipWhitespace();
            if (peek() != ':') {
                throw error("expected ':' after object key");
            }
            position++;
            skipWhitespace();
            Object value = readValue(depth + 1);
            if (result.containsKey(key)) {
                position = keyStart;
                throw error("duplicate object key \"" + key + "\"");
            }
            result.put(key, value);
            skipWhitespace();
            char next = peek();
            position++;
            if (next == '}') {
                return Collections.unmodifiableMap(result);
            }
            if (next != ',') {
                position--;
                throw error("expected ',' or '}' in object");
            }
        }
    }

    private List<Object> readArray(int depth) {
        position++;
        List<Object> result = new ArrayList<>();
        skipWhitespace();
        if (peek() == ']') {
            position++;
            return Collections.unmodifiableList(result);
        }
        while (true) {
            skipWhitespace();
            result.add(readValue(depth + 1));
            skipWhitespace();
            char next = peek();
            position++;
            if (next == ']') {
                return Collections.unmodifiableList(result);
            }
            if (next != ',') {
                position--;
                throw error("expected ',' or ']' in array");
            }
        }
    }

    private String readString() {
        position++;
        StringBuilder out = new StringBuilder();
        while (true) {
            if (position >= text.length()) {
                throw error("unterminated string");
            }
            char c = text.charAt(position++);
            if (c == '"') {
                return out.toString();
            }
            if (c < 0x20) {
                position--;
                throw error("unescaped control character in string");
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (position >= text.length()) {
                throw error("unterminated escape");
            }
            char e = text.charAt(position++);
            switch (e) {
                case '"': out.append('"'); break;
                case '\\': out.append('\\'); break;
                case '/': out.append('/'); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u': out.append(readHex4()); break;
                default:
                    position--;
                    throw error("invalid escape '\\" + printable(e) + "'");
            }
        }
    }

    private char readHex4() {
        if (position + 4 > text.length()) {
            throw error("truncated unicode escape");
        }
        int value = 0;
        for (int i = 0; i < 4; i++) {
            int digit = Character.digit(text.charAt(position + i), 16);
            if (digit < 0) {
                throw error("invalid unicode escape");
            }
            value = (value << 4) | digit;
        }
        position += 4;
        return (char) value;
    }

    private Object readNumber() {
        int start = position;
        if (peek() == '-') {
            position++;
        }
        if (position >= text.length()) {
            throw error("truncated number");
        }
        char first = text.charAt(position);
        if (first == '0') {
            position++;
            if (position < text.length() && isDigit(text.charAt(position))) {
                throw error("leading zero in number");
            }
        } else if (isDigit(first)) {
            while (position < text.length() && isDigit(text.charAt(position))) {
                position++;
            }
        } else {
            throw error("invalid number");
        }
        boolean integral = true;
        if (position < text.length() && text.charAt(position) == '.') {
            integral = false;
            position++;
            requireDigits();
        }
        if (position < text.length() && (text.charAt(position) == 'e' || text.charAt(position) == 'E')) {
            integral = false;
            position++;
            if (position < text.length() && (text.charAt(position) == '+' || text.charAt(position) == '-')) {
                position++;
            }
            requireDigits();
        }
        String literal = text.substring(start, position);
        if (integral) {
            try {
                return Long.valueOf(literal);
            } catch (NumberFormatException overflow) {
                return new BigDecimal(literal);
            }
        }
        return new BigDecimal(literal);
    }

    private void requireDigits() {
        int start = position;
        while (position < text.length() && isDigit(text.charAt(position))) {
            position++;
        }
        if (position == start) {
            throw error("expected digits in number");
        }
    }

    private void expectLiteral(String literal) {
        if (!text.startsWith(literal, position)) {
            throw error("invalid literal");
        }
        position += literal.length();
    }

    private void skipWhitespace() {
        while (position < text.length()) {
            char c = text.charAt(position);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                position++;
            } else {
                return;
            }
        }
    }

    private char peek() {
        if (position >= text.length()) {
            throw error("unexpected end of input");
        }
        return text.charAt(position);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static String printable(char c) {
        return c < 0x20 || c > 0x7e ? String.format("\\u%04x", (int) c) : String.valueOf(c);
    }

    private ActionCatalogException error(String message) {
        int line = 1;
        int column = 1;
        int end = Math.min(position, text.length());
        for (int i = 0; i < end; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
        }
        return new ActionCatalogException("invalid JSON at line " + line + ", column " + column + ": " + message);
    }
}
