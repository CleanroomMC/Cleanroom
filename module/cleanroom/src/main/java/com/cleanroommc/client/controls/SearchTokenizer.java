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
        List<Token> group = new ArrayList<>();
        if (filterText.isEmpty()) {
            return group;
        }

        StringBuilder current = new StringBuilder();
        boolean mapping = false;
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
                    if (current.length() > 0) {
                        addToken(group, current, mapping);
                        current.setLength(0);
                    }
                    mapping = false;
                    continue;
                }
                if (!mapping && c == ':' && current.length() > 0) {
                    mapping = true;
                }
            }
            current.append(c);
        }

        addToken(group, current, mapping);

        return group;
    }

    private static void addToken(List<Token> tokens, StringBuilder content, boolean mapping) {
        String text = content.toString().trim();
        if (!text.isEmpty()) {
            tokens.add(new Token(text, mapping));
        }
    }

    public record Token(String text, boolean mapping) { }

}
