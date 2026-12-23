package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A small JSON reader and writer. Objects are LinkedHashMap, arrays are ArrayList. */
public final class Json {
    private static final int MAX_DEPTH = 200;

    private Json() {}

    public static final class ParseException extends RuntimeException {
        public ParseException(String message) { super(message); }
    }

    // ---- building and reading ----

    /** obj("a", 1, "b", 2). A null value is written as null. */
    public static Map<String, Object> obj(Object... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("odd number of values");
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return out;
    }

    public static List<Object> arr(Object... items) {
        List<Object> out = new ArrayList<Object>(items.length);
        for (Object item : items) out.add(item);
        return out;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : new LinkedHashMap<String, Object>();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object value) {
        return value instanceof List ? (List<Object>) value : new ArrayList<Object>();
    }

    public static String str(Map<String, Object> m, String key) { return str(m, key, ""); }

    public static String str(Map<String, Object> m, String key, String fallback) {
        Object v = m.get(key);
        return v == null ? fallback : String.valueOf(v);
    }

    public static long num(Map<String, Object> m, String key, long fallback) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try { return Long.parseLong(((String) v).trim()); } catch (NumberFormatException e) { return fallback; }
        }
        return fallback;
    }

    public static boolean bool(Map<String, Object> m, String key, boolean fallback) {
        Object v = m.get(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).longValue() != 0;
        if (v instanceof String) return "true".equalsIgnoreCase((String) v) || "1".equals(v);
        return fallback;
    }

    // ---- writing ----

    public static String write(Object value) {
        StringBuilder sb = new StringBuilder();
        write(sb, value, 0, -1);
        return sb.toString();
    }

    public static String pretty(Object value) {
        StringBuilder sb = new StringBuilder();
        write(sb, value, 0, 0);
        return sb.toString();
    }

    private static void newline(StringBuilder sb, int indent) {
        if (indent < 0) return;
        sb.append('\n');
        for (int i = 0; i < indent; i++) sb.append("  ");
    }

    private static void write(StringBuilder sb, Object v, int depth, int indent) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("JSON is nested too deeply");
        int inner = indent < 0 ? -1 : indent + 1;
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String) {
            quote(sb, (String) v);
        } else if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) sb.append("null");
            else sb.append(v.toString());
        } else if (v instanceof Number || v instanceof Boolean) {
            sb.append(v.toString());
        } else if (v instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) v;
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                newline(sb, inner);
                quote(sb, String.valueOf(e.getKey()));
                sb.append(indent < 0 ? ":" : ": ");
                write(sb, e.getValue(), depth + 1, inner);
            }
            if (!first) newline(sb, indent);
            sb.append('}');
        } else if (v instanceof Iterable) {
            sb.append('[');
            boolean first = true;
            for (Object item : (Iterable<?>) v) {
                if (!first) sb.append(',');
                first = false;
                newline(sb, inner);
                write(sb, item, depth + 1, inner);
            }
            if (!first) newline(sb, indent);
            sb.append(']');
        } else {
            quote(sb, v.toString());
        }
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    // U+2028/9 end a line in old JavaScript; "<" keeps "</script>" out of the page.
                    if (c < 0x20 || c == 0x2028 || c == 0x2029 || c == '<' || Character.isSurrogate(c) && !paired(s, i)) {
                        sb.append("\\u");
                        String hex = Integer.toHexString(c);
                        for (int p = hex.length(); p < 4; p++) sb.append('0');
                        sb.append(hex);
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    private static boolean paired(String s, int i) {
        char c = s.charAt(i);
        if (Character.isHighSurrogate(c)) return i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1));
        return i > 0 && Character.isHighSurrogate(s.charAt(i - 1));
    }

    // ---- reading ----

    public static Object parse(String text) {
        if (text == null) throw new ParseException("no JSON");
        Reader r = new Reader(text);
        r.space();
        Object v = r.value(0);
        r.space();
        if (r.pos != text.length()) throw new ParseException("extra text after JSON at " + r.pos);
        return v;
    }

    public static Map<String, Object> parseObject(String text) {
        Object v = parse(text);
        if (!(v instanceof Map)) throw new ParseException("expected a JSON object");
        return map(v);
    }

    private static final class Reader {
        final String s;
        int pos;

        Reader(String s) { this.s = s; }

        void space() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++;
                else return;
            }
        }

        ParseException bad(String what) { return new ParseException(what + " at " + pos); }

        char peek() {
            if (pos >= s.length()) throw bad("JSON ended early");
            return s.charAt(pos);
        }

        Object value(int depth) {
            if (depth > MAX_DEPTH) throw bad("JSON is nested too deeply");
            char c = peek();
            if (c == '{') {
                pos++;
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                space();
                if (peek() == '}') { pos++; return m; }
                while (true) {
                    space();
                    if (peek() != '"') throw bad("expected a name");
                    String key = string();
                    space();
                    if (peek() != ':') throw bad("expected ':'");
                    pos++;
                    space();
                    m.put(key, value(depth + 1));
                    space();
                    char n = peek();
                    pos++;
                    if (n == '}') return m;
                    if (n != ',') throw bad("expected ',' or '}'");
                }
            }
            if (c == '[') {
                pos++;
                List<Object> a = new ArrayList<Object>();
                space();
                if (peek() == ']') { pos++; return a; }
                while (true) {
                    space();
                    a.add(value(depth + 1));
                    space();
                    char n = peek();
                    pos++;
                    if (n == ']') return a;
                    if (n != ',') throw bad("expected ',' or ']'");
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            return number();
        }

        Object number() {
            int start = pos;
            if (peek() == '-') pos++;
            int digits = pos;
            while (pos < s.length() && Character.digit(s.charAt(pos), 10) >= 0 && s.charAt(pos) < 128) pos++;
            if (pos == digits) throw bad("unexpected character");
            if (s.charAt(digits) == '0' && pos - digits > 1) throw bad("number starts with 0");
            boolean whole = true;
            if (pos < s.length() && s.charAt(pos) == '.') {
                whole = false;
                pos++;
                int f = pos;
                while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
                if (pos == f) throw bad("number ends with '.'");
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                whole = false;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                int f = pos;
                while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
                if (pos == f) throw bad("number has an empty exponent");
            }
            String t = s.substring(start, pos);
            if (whole) {
                try { return Long.parseLong(t); } catch (NumberFormatException e) { return new java.math.BigInteger(t); }
            }
            return Double.parseDouble(t);
        }

        String string() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = peek();
                pos++;
                if (c == '"') return sb.toString();
                if (c < 0x20) throw bad("control character in text");
                if (c != '\\') { sb.append(c); continue; }
                char e = peek();
                pos++;
                switch (e) {
                    case '"': case '\\': case '/': sb.append(e); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (pos + 4 > s.length()) throw bad("short \\u");
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            int d = Character.digit(s.charAt(pos + i), 16);
                            if (d < 0) throw bad("bad \\u");
                            code = code * 16 + d;
                        }
                        sb.append((char) code);
                        pos += 4;
                        break;
                    default: throw bad("bad escape");
                }
            }
        }
    }
}
