/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.dialect;

import com.cleanroommc.cleanroom.strata.Reported;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.internal.LazilyParsedNumber;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.MalformedJsonException;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Supplier;

/**
 * Reads JSON into Gson's {@link JsonElement} at {@link Strictness#LEGACY_STRICT},
 * the strictness 1.12's {@code JsonUtils} reads with.
 * <p>
 * Valid UTF-8 documents up to nesting depth 64 parse through a fast direct byte parser, falling back to Gson on
 * syntax errors or deeper nesting so exact Gson diagnostics are preserved.
 */
public final class JsonDialect {

    static final TypeAdapter<JsonElement> ADAPTER = new Gson().getAdapter(JsonElement.class);
    private static final int WHOLE = 4096;
    private static final int MAX_FAST_DEPTH = 64;

    private JsonDialect() { }

    /**
     * Reads the only document in {@code bytes}.
     */
    public static JsonElement parse(byte[] bytes) throws IOException {
        JsonElement fast = tryFastParse(bytes);
        if (fast != null) {
            return fast;
        }
        JsonReader reader = reader(bytes);
        JsonElement element = ADAPTER.read(reader);
        JsonToken trailing = reader.peek();
        if (trailing != JsonToken.END_DOCUMENT) {
            throw new MalformedJsonException("Expected END_DOCUMENT but was " + trailing + ", " + reader);
        }
        return element;
    }

    /**
     * Reads the first document in {@code bytes}, and logs an error when more text follows.
     *
     * @param file names the file in the log
     */
    public static JsonElement parse(byte[] bytes, Supplier<String> file) throws IOException {
        JsonElement fast = tryFastParse(bytes);
        if (fast != null) {
            return fast;
        }
        JsonReader reader = reader(bytes);
        JsonElement element = ADAPTER.read(reader);
        boolean trailing;
        try {
            trailing = reader.peek() != JsonToken.END_DOCUMENT;
        } catch (MalformedJsonException e) {
            trailing = true;
        }
        if (trailing) {
            Reported.error(CleanroomLog.strata(),
                    "Only the first JSON document in " + file.get() + " is read, but there is more text after it, "
                            + reader);
        }
        return element;
    }

    /**
     * Reads the first document again from bytes that {@link #parse(byte[], Supplier)} took, and ignores what follows.
     */
    public static JsonElement parseFirst(byte[] bytes) throws IOException {
        JsonElement fast = tryFastParse(bytes);
        return fast != null ? fast : ADAPTER.read(reader(bytes));
    }

    /**
     * Compact UTF-8 JSON bytes for a {@link JsonElement}, preserving exact numeric tokens.
     */
    public static byte[] writeBytes(JsonElement element) {
        return element.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * @return null for anything but one valid document, which Gson then reads for its exact errors
     */
    private static @Nullable JsonElement tryFastParse(byte[] bytes) {
        int start = bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF
                ? 3
                : 0;
        FastParser parser = new FastParser(bytes, start, bytes.length);
        JsonElement value = parser.parseValue(0);
        if (value == null) {
            return null;
        }
        parser.skipWhitespace();
        return parser.pos == bytes.length ? value : null;
    }

    private static JsonReader reader(byte[] bytes) {
        int start = bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF
                ? 3
                : 0;
        int len = bytes.length - start;
        JsonReader reader = new JsonReader(len <= WHOLE
                        ? new StringReader(new String(bytes, start, len, StandardCharsets.UTF_8))
                        : new InputStreamReader(new ByteArrayInputStream(bytes, start, len), StandardCharsets.UTF_8));
        reader.setStrictness(Strictness.LEGACY_STRICT);
        return reader;
    }

    /**
     * Recursive-descent parser over UTF-8 bytes, returning Gson nodes. Returns null on any error, non-strict
     * token, invalid UTF-8 byte sequence, or excessive nesting so callers fall back to Gson for exact error reporting.
     */
    private static final class FastParser {

        private final byte[] buf;
        private final int end;

        int pos;
        private char @Nullable [] scratch;

        FastParser(byte[] buf, int pos, int end) {
            this.buf = buf;
            this.pos = pos;
            this.end = end;
        }

        private static int hex(byte b) {
            if (b >= '0' && b <= '9') {
                return b - '0';
            }
            if (b >= 'a' && b <= 'f') {
                return b - 'a' + 10;
            }
            if (b >= 'A' && b <= 'F') {
                return b - 'A' + 10;
            }
            return -1;
        }

        @Nullable
        JsonElement parseValue(int depth) {
            if (depth > MAX_FAST_DEPTH) {
                return null;
            }
            skipWhitespace();
            if (pos >= end) {
                return null;
            }
            byte b = buf[pos];
            return switch (b) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> {
                    String s = parseString();
                    yield s == null ? null : new JsonPrimitive(s);
                }
                case 't' -> matchLiteral('r', 'u', 'e') ? new JsonPrimitive(Boolean.TRUE) : null;
                case 'f' -> matchLiteral('a', 'l', 's', 'e') ? new JsonPrimitive(Boolean.FALSE) : null;
                case 'n' -> matchLiteral('u', 'l', 'l') ? JsonNull.INSTANCE : null;
                default -> (b == '-' || (b >= '0' && b <= '9')) ? parseNumber() : null;
            };
        }

        void skipWhitespace() {
            while (pos < end) {
                byte b = buf[pos];
                if (b == ' ' || b == '\n' || b == '\r' || b == '\t') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private @Nullable JsonObject parseObject(int depth) {
            pos++; // '{'
            JsonObject obj = new JsonObject();
            skipWhitespace();
            if (pos < end && buf[pos] == '}') {
                pos++;
                return obj;
            }
            while (true) {
                skipWhitespace();
                if (pos >= end || buf[pos] != '"') {
                    return null;
                }
                String key = parseString();
                if (key == null) {
                    return null;
                }
                skipWhitespace();
                if (pos >= end || buf[pos++] != ':') {
                    return null;
                }
                JsonElement val = parseValue(depth);
                if (val == null) {
                    return null;
                }
                obj.add(key, val);
                skipWhitespace();
                if (pos >= end) {
                    return null;
                }
                byte sep = buf[pos++];
                if (sep == '}') {
                    return obj;
                }
                if (sep != ',') {
                    return null;
                }
            }
        }

        private @Nullable JsonArray parseArray(int depth) {
            pos++; // '['
            JsonArray arr = new JsonArray();
            skipWhitespace();
            if (pos < end && buf[pos] == ']') {
                pos++;
                return arr;
            }
            while (true) {
                JsonElement val = parseValue(depth);
                if (val == null) {
                    return null;
                }
                arr.add(val);
                skipWhitespace();
                if (pos >= end) {
                    return null;
                }
                byte sep = buf[pos++];
                if (sep == ']') {
                    return arr;
                }
                if (sep != ',') {
                    return null;
                }
            }
        }

        private @Nullable String parseString() {
            int start = ++pos; // Skip opening '"'
            while (pos < end) {
                int c = buf[pos];
                if (c == '"') {
                    // Only ASCII so far, where one byte is one char
                    return new String(buf, start, pos++ - start, StandardCharsets.ISO_8859_1);
                }
                // An escape, a control character or a non-ASCII byte, which is negative here
                if (c == '\\' || c < 0 || c < 0x20) {
                    return parseStringSlow(start);
                }
                pos++;
            }
            return null;
        }

        private @Nullable String parseStringSlow(int start) {
            // What parseString already passed is ASCII, so it is copied as is
            int prefixLen = pos - start;
            char[] out = scratch;
            if (out == null || out.length < Math.max(64, prefixLen + 32)) {
                out = scratch = new char[Math.max(64, prefixLen + 32)];
            }
            for (int i = 0; i < prefixLen; i++) {
                out[i] = (char) buf[start + i];
            }
            int len = prefixLen;
            while (pos < end) {
                int b = buf[pos++] & 0xFF;
                if (b == '"') {
                    return new String(out, 0, len);
                }
                if (b < 0x20) {
                    return null;
                }
                if (b == '\\') {
                    if (pos >= end) {
                        return null;
                    }
                    byte esc = buf[pos++];
                    char ch;
                    switch (esc) {
                        case '"' -> ch = '"';
                        case '\\' -> ch = '\\';
                        case '/' -> ch = '/';
                        case 'b' -> ch = '\b';
                        case 'f' -> ch = '\f';
                        case 'n' -> ch = '\n';
                        case 'r' -> ch = '\r';
                        case 't' -> ch = '\t';
                        case 'u' -> {
                            int hex = parseHex4();
                            if (hex < 0) {
                                return null;
                            }
                            ch = (char) hex;
                        }
                        default -> {
                            return null;
                        }
                    }
                    out = ensure(out, len + 1);
                    out[len++] = ch;
                } else if (b < 0x80) {
                    out = ensure(out, len + 1);
                    out[len++] = (char) b;
                } else if ((b & 0xE0) == 0xC0) {
                    if (pos >= end) {
                        return null;
                    }
                    int b2 = buf[pos++] & 0xFF;
                    if ((b2 & 0xC0) != 0x80) {
                        return null;
                    }
                    int cp = ((b & 0x1F) << 6) | (b2 & 0x3F);
                    // Overlong, this fits in one byte
                    if (cp < 0x80) {
                        return null;
                    }
                    out = ensure(out, len + 1);
                    out[len++] = (char) cp;
                } else if ((b & 0xF0) == 0xE0) {
                    if (pos + 1 >= end) {
                        return null;
                    }
                    int b2 = buf[pos++] & 0xFF;
                    int b3 = buf[pos++] & 0xFF;
                    if ((b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                        return null;
                    }
                    int cp = ((b & 0x0F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F);
                    // Overlong, or half of a surrogate pair, which UTF-8 forbids
                    if (cp < 0x800 || (cp >= 0xD800 && cp <= 0xDFFF)) {
                        return null;
                    }
                    out = ensure(out, len + 1);
                    out[len++] = (char) cp;
                } else if ((b & 0xF8) == 0xF0) {
                    if (pos + 2 >= end) {
                        return null;
                    }
                    int b2 = buf[pos++] & 0xFF;
                    int b3 = buf[pos++] & 0xFF;
                    int b4 = buf[pos++] & 0xFF;
                    if ((b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80 || (b4 & 0xC0) != 0x80) {
                        return null;
                    }
                    int cp = ((b & 0x07) << 18) | ((b2 & 0x3F) << 12) | ((b3 & 0x3F) << 6) | (b4 & 0x3F);
                    // Overlong, or past the last code point
                    if (cp < 0x10000 || cp > 0x10FFFF) {
                        return null;
                    }
                    out = ensure(out, len + 2);
                    // Java stores these as a surrogate pair
                    cp -= 0x10000;
                    out[len++] = (char) (0xD800 | (cp >> 10));
                    out[len++] = (char) (0xDC00 | (cp & 0x3FF));
                } else {
                    return null;
                }
            }
            return null;
        }

        private char[] ensure(char[] out, int needed) {
            if (needed <= out.length) {
                return out;
            }
            int size = Math.max(out.length << 1, needed);
            return scratch = Arrays.copyOf(out, size);
        }

        private int parseHex4() {
            if (pos + 4 > end) {
                return -1;
            }
            int v = 0;
            for (int i = 0; i < 4; i++) {
                int h = hex(buf[pos++]);
                if (h < 0) {
                    return -1;
                }
                v = (v << 4) | h;
            }
            return v;
        }

        private @Nullable JsonPrimitive parseNumber() {
            int start = pos;
            if (buf[pos] == '-') {
                pos++;
                if (pos >= end) {
                    return null;
                }
            }
            byte first = buf[pos++];
            if (first == '0') {
                // Leading zeros are forbidden in JSON
            } else if (first >= '1' && first <= '9') {
                while (pos < end && buf[pos] >= '0' && buf[pos] <= '9') {
                    pos++;
                }
            } else {
                return null;
            }
            if (pos < end && buf[pos] == '.') {
                pos++;
                int fracStart = pos;
                while (pos < end && buf[pos] >= '0' && buf[pos] <= '9') {
                    pos++;
                }
                if (pos == fracStart) {
                    return null;
                }
            }
            if (pos < end && (buf[pos] == 'e' || buf[pos] == 'E')) {
                pos++;
                if (pos < end && (buf[pos] == '+' || buf[pos] == '-')) {
                    pos++;
                }
                int expStart = pos;
                while (pos < end && buf[pos] >= '0' && buf[pos] <= '9') {
                    pos++;
                }
                if (pos == expStart) {
                    return null;
                }
            }
            // Gson's JsonReader must fit the token and one lookahead character in its buffer
            if (pos - start >= 1024) {
                return null;
            }
            String token = new String(buf, start, pos - start, StandardCharsets.ISO_8859_1);
            // Keeps the number as text until it is asked for, as Gson does
            return new JsonPrimitive(new LazilyParsedNumber(token));
        }

        private boolean matchLiteral(char c1, char c2, char c3) {
            if (pos + 4 > end || buf[pos + 1] != c1 || buf[pos + 2] != c2 || buf[pos + 3] != c3) {
                return false;
            }
            pos += 4;
            return true;
        }

        private boolean matchLiteral(char c1, char c2, char c3, char c4) {
            if (pos + 5 > end || buf[pos + 1] != c1 || buf[pos + 2] != c2 || buf[pos + 3] != c3 || buf[pos + 4] != c4) {
                return false;
            }
            pos += 5;
            return true;
        }

    }

}
