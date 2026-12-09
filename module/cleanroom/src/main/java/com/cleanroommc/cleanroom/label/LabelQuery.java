/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * A glob over label names, as in {@code #*:ingot/**}. {@code *} as the namespace matches any namespace. In the path,
 * {@code *} matches one segment and {@code **} any number of segments, none included.
 */
final class LabelQuery implements Predicate<Namespaced> {

    private static final Pattern PART = Pattern.compile("[a-z0-9_.-]+|\\*|\\*\\*");

    private final String pattern;
    private final @Nullable String namespace;
    private final String[] segments;
    private final String prefix;

    private LabelQuery(String pattern, @Nullable String namespace, String[] segments, String prefix) {
        this.pattern = pattern;
        this.namespace = namespace;
        this.segments = segments;
        this.prefix = prefix;
    }

    static boolean isQuery(String value) {
        return value.indexOf('*') >= 0;
    }

    /**
     * @param pattern without the {@code #}
     */
    static LabelQuery parse(String pattern) {
        int colon = pattern.indexOf(':');
        if (colon <= 0) {
            throw new JsonSyntaxException("Expected '#namespace:path' with '*' or '**', got '#" + pattern + "'");
        }
        String namespace = pattern.substring(0, colon);
        String[] segments = pattern.substring(colon + 1).split("/", -1);
        if (!namespace.equals("*") && !PART.matcher(namespace).matches() || namespace.equals("**")) {
            throw new JsonSyntaxException("Bad namespace in '#" + pattern + "'");
        }
        StringBuilder prefix = new StringBuilder();
        boolean literal = true;
        for (String segment : segments) {
            if (!PART.matcher(segment).matches()) {
                throw new JsonSyntaxException("Bad path segment '" + segment + "' in '#" + pattern + "'");
            }
            if (literal && segment.startsWith("*")) {
                literal = false;
            } else if (literal) {
                prefix.append(segment).append('/');
            }
        }
        return new LabelQuery(pattern, namespace.equals("*") ? null : namespace, segments, prefix.toString());
    }

    @Override
    public String toString() {
        return pattern;
    }

    @Override
    public boolean test(Namespaced label) {
        return (namespace == null || namespace.equals(label.namespace())) && matches(label.path().split("/", -1), 0, 0);
    }

    private boolean matches(String[] path, int at, int from) {
        if (at == segments.length) {
            return from == path.length;
        }
        if (segments[at].equals("**")) {
            for (int next = from; next <= path.length; next++) {
                if (matches(path, at + 1, next)) {
                    return true;
                }
            }
            return false;
        }
        return from < path.length
                && (segments[at].equals("*") || segments[at].equals(path[from]))
                && matches(path, at + 1, from + 1);
    }

    /**
     * The labels of one bake sorted by path, so a query walks only the paths under its literal prefix.
     */
    static final class Names {

        private final Namespaced[] labels;
        private final String[] paths;

        Names(Collection<Namespaced> labels) {
            Namespaced[] unsorted = labels.toArray(Namespaced[]::new);
            String[] keys = new String[unsorted.length];
            Integer[] order = new Integer[unsorted.length];
            for (int i = 0; i < unsorted.length; i++) {
                keys[i] = unsorted[i].path() + '/';
                order[i] = i;
            }

            // Sorts with the '/' the search uses, since '-' and '.' sort before it
            Arrays.sort(order, Comparator.comparing(i -> keys[i]));
            this.labels = new Namespaced[unsorted.length];
            this.paths = new String[unsorted.length];
            for (int i = 0; i < order.length; i++) {
                this.labels[i] = unsorted[order[i]];
                this.paths[i] = keys[order[i]];
            }
        }

        /**
         * In path order.
         */
        List<Namespaced> match(LabelQuery query) {
            int at = Arrays.binarySearch(paths, query.prefix);
            at = at < 0 ? -at - 1 : at;
            // Namespaces share paths, and the search lands on any of the equal ones
            while (at > 0 && paths[at - 1].equals(query.prefix)) {
                at--;
            }
            List<Namespaced> out = new ArrayList<>();
            for (; at < paths.length && paths[at].startsWith(query.prefix); at++) {
                if (query.test(labels[at])) {
                    out.add(labels[at]);
                }
            }
            return out;
        }

    }

}
