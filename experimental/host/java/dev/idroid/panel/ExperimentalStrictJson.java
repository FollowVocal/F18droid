// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** R117.1.4 strict ASCII JSON parser: rejects duplicate keys, floats and non-ASCII. */
final class ExperimentalStrictJson {
    static final class ParseException extends Exception {
        ParseException(String m) { super(m); }
    }

    private final String s;
    private int pos;

    private ExperimentalStrictJson(String s) { this.s = s; }

    static Object parse(String text) throws ParseException {
        if (text == null) throw new ParseException("null input");
        for (int i = 0; i < text.length(); ++i) {
            char c = text.charAt(i);
            if (c > 0x7f) throw new ParseException("non-ascii input");
        }
        ExperimentalStrictJson p = new ExperimentalStrictJson(text);
        p.skipWs();
        Object v = p.value(0);
        p.skipWs();
        if (p.pos != text.length()) throw new ParseException("trailing characters");
        return v;
    }

    private void skipWs() {
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') ++pos;
            else break;
        }
    }

    private Object value(int depth) throws ParseException {
        if (depth > 6) throw new ParseException("nesting too deep");
        skipWs();
        if (pos >= s.length()) throw new ParseException("unexpected end");
        char c = s.charAt(pos);
        if (c == '"') return string();
        if (c == '{') return object(depth);
        if (c == '[') return array(depth);
        if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
        if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
        if (s.startsWith("null", pos)) { pos += 4; return null; }
        if (c >= '0' && c <= '9') return uint();
        throw new ParseException("unexpected token");
    }

    private Map<String, Object> object(int depth) throws ParseException {
        ++pos;
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        skipWs();
        if (pos < s.length() && s.charAt(pos) == '}') { ++pos; return m; }
        for (;;) {
            skipWs();
            String k = string();
            if (m.containsKey(k)) throw new ParseException("duplicate JSON key: " + k);
            skipWs();
            if (pos >= s.length() || s.charAt(pos) != ':') throw new ParseException("expected ':'");
            ++pos;
            m.put(k, value(depth + 1));
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ',') { ++pos; continue; }
            if (pos < s.length() && s.charAt(pos) == '}') { ++pos; return m; }
            throw new ParseException("expected ',' or '}'");
        }
    }

    private List<Object> array(int depth) throws ParseException {
        ++pos;
        List<Object> a = new ArrayList<Object>();
        skipWs();
        if (pos < s.length() && s.charAt(pos) == ']') { ++pos; return a; }
        for (;;) {
            a.add(value(depth + 1));
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ',') { ++pos; continue; }
            if (pos < s.length() && s.charAt(pos) == ']') { ++pos; return a; }
            throw new ParseException("expected ',' or ']'");
        }
    }

    private String string() throws ParseException {
        if (pos >= s.length() || s.charAt(pos) != '"') throw new ParseException("expected string");
        ++pos;
        StringBuilder out = new StringBuilder();
        while (pos < s.length()) {
            char c = s.charAt(pos++);
            if (c == '"') return out.toString();
            if (c < 0x20) throw new ParseException("control char");
            if (c != '\\') { out.append(c); continue; }
            if (pos >= s.length()) throw new ParseException("unfinished escape");
            char e = s.charAt(pos++);
            switch (e) {
                case '"': out.append('"'); break;
                case '\\': out.append('\\'); break;
                case '/': out.append('/'); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u': {
                    if (pos + 4 > s.length()) throw new ParseException("short unicode escape");
                    int v = 0;
                    for (int i = 0; i < 4; ++i) {
                        char h = s.charAt(pos++);
                        v <<= 4;
                        if (h >= '0' && h <= '9') v |= h - '0';
                        else if (h >= 'a' && h <= 'f') v |= h - 'a' + 10;
                        else if (h >= 'A' && h <= 'F') v |= h - 'A' + 10;
                        else throw new ParseException("bad unicode escape");
                    }
                    if (v == 0 || v > 0x7f) throw new ParseException("non-ascii unicode escape");
                    out.append((char) v);
                    break;
                }
                default: throw new ParseException("bad escape");
            }
        }
        throw new ParseException("unterminated string");
    }

    private Long uint() throws ParseException {
        if (s.charAt(pos) == '0' && pos + 1 < s.length()
                && s.charAt(pos + 1) >= '0' && s.charAt(pos + 1) <= '9')
            throw new ParseException("leading zero");
        int start = pos;
        while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') ++pos;
        if (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == '.' || c == 'e' || c == 'E') throw new ParseException("non-integer number");
        }
        try {
            return Long.valueOf(Long.parseLong(s.substring(start, pos)));
        } catch (NumberFormatException e) {
            throw new ParseException("integer overflow");
        }
    }
}