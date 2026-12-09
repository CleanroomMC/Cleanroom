/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

/**
 * Exclusion prefixes under LaunchWrapper's rule, so {@code com.foo} also matches {@code com.foobar}. One binary search
 * per check.
 */
public final class PrefixSet implements Predicate<String> {

    static final PrefixSet EMPTY = new PrefixSet(new String[0]);

    // Sorted with covered prefixes dropped, so only the greatest prefix at or below a name can match it
    private final String[] prefixes;

    private PrefixSet(String[] prefixes) {
        this.prefixes = prefixes;
    }

    public static PrefixSet of(Collection<String> prefixes) {
        List<String> kept = new ArrayList<>();
        for (String prefix : prefixes.stream().distinct().sorted().toList()) {
            if (kept.isEmpty() || !prefix.startsWith(kept.getLast())) {
                kept.add(prefix);
            }
        }
        return new PrefixSet(kept.toArray(String[]::new));
    }

    @Override
    public boolean test(String name) {
        int at = Arrays.binarySearch(prefixes, name);
        if (at >= 0) {
            return true;
        }
        int below = -at - 2;
        return below >= 0 && name.startsWith(prefixes[below]);
    }

}
