/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.client.controls;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

/**
 * Splits filter text into tokens.
 * <p>
 * Within a clause, tokens are separated by whitespace, unless the whitespace is inside quotes.
 * Quotes may start anywhere in a token, so a prefix can be applied to a quoted phrase ({@code category:"Cleanroom"}),
 * and text following the closing quote stays part of the same token.
 */
public final class SearchTokenizer {

    private SearchTokenizer() { }

    public static List<Token> tokenize(String filterText) {
        if (filterText.isEmpty()) {
            return List.of();
        }

        List<Token> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        String key = null;
        boolean insideQuotes = false;
        boolean escaped = false;

        for (int i = 0; i < filterText.length(); i++) {
            char c = filterText.charAt(i);

            if (escaped) {
                current.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '"') {
                insideQuotes = !insideQuotes;
                continue;
            }

            if (!insideQuotes) {
                if (Character.isWhitespace(c)) {
                    if (!current.isEmpty()) {
                        tokens.add(new Token(key, current.toString().trim()));
                        current.setLength(0);
                        key = null;
                    }
                    continue;
                }
                if (key == null && c == ':' && !current.isEmpty()) {
                    key = current.toString();
                    current.setLength(0);
                    continue;
                }
            }
            current.append(c);
        }

        if (!current.isEmpty()) {
            tokens.add(new Token(key, current.toString().trim()));
        }

        return tokens;
    }

    public record Token(@Nullable String key, String value) {

        public Token(String value) {
            this(null, value);
        }

        public boolean hasKey() {
            return key != null;
        }

    }

}
