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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class PrefixSetTest {

    private static String name(Random random, String[] parts, int most) {
        StringBuilder name = new StringBuilder();
        for (int i = random.nextInt(most) + 1; i > 0; i--) {
            name.append(parts[random.nextInt(parts.length)]);
        }
        return name.toString();
    }

    @Test
    void agreesWithAScanOfEveryPrefix() {
        Random random = new Random(1);
        String[] parts = { "com.", "a", "b", ".", "$", "1", "Core" };
        List<String> prefixes = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            prefixes.add(name(random, parts, 4));
        }
        PrefixSet set = PrefixSet.of(prefixes);
        for (int i = 0; i < 20_000; i++) {
            String name = name(random, parts, 7);
            assertThat(set.test(name)).as(name).isEqualTo(prefixes.stream().anyMatch(name::startsWith));
        }
        assertThat(PrefixSet.EMPTY.test("com.a")).isFalse();
    }

}
