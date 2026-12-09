/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class NamePoolTest {

    @Test
    void findsEveryNameAndNothingElse() {
        Random random = new Random(1);
        String[] parts = {
                "assets/", "mod", "/textures/", "blocks/", "a", "b", "_", "é", "日", "😀", "\uD83D", "\uDE00", "\0",
                ".png", ".json"
        };
        TreeSet<String> names = new TreeSet<>();
        List<String> misses = new ArrayList<>();
        while (names.size() < 5_000) {
            StringBuilder name = new StringBuilder();
            for (int i = random.nextInt(8) + 1; i > 0; i--) {
                name.append(parts[random.nextInt(parts.length)]);
            }
            names.add(name.toString());
        }
        for (String name : names) {
            misses.add(name + "x");
            misses.add(name.substring(0, name.length() - 1));
        }
        misses.add("");
        misses.removeAll(names);
        NamePool pool = NamePool.of(names);
        int searched = 200;

        // A fresh pool searches its blocks before it builds its table, so ask out of order
        List<String> asked = new ArrayList<>(names);
        asked.addAll(misses);
        Collections.shuffle(asked, random);
        for (String name : asked) {
            assertThat(NamePool.of(names.headSet(name, true)).indexOf(name))
                    .as(name)
                    .isEqualTo(names.contains(name) ? names.headSet(name).size() : -1);
            if (--searched == 0) {
                break;
            }
        }

        List<String> sorted = new ArrayList<>(names);
        for (int i = 0; i < sorted.size(); i++) {
            String name = sorted.get(i);
            assertThat(pool.indexOf(name)).isEqualTo(i);
            assertThat(pool.matches(i, name + ".class", name.length())).as(name).isTrue();
            assertThat(pool.matches(i, name + ".class", name.length() + 1)).as(name).isFalse();
            assertThat(pool.matches(i, name, name.length() - 1)).as(name).isFalse();
        }
        for (String miss : misses) {
            assertThat(pool.indexOf(miss)).as(miss).isEqualTo(-1);
        }
        assertThat(NamePool.EMPTY.indexOf("a")).isEqualTo(-1);
    }

    @Test
    void iteratesAndListsAFolderAcrossBlocks() {
        List<String> names = Stream.concat(IntStream.range(0, 40)
                        .mapToObj(i -> "com/example/pkg" + i / 10 + "/Name" + i),
                Stream.of("é", "日本", "a"))
                .sorted()
                .toList();
        NamePool pool = NamePool.of(names);

        assertThat(pool).containsExactlyElementsOf(names);
        assertThat(pool.under("com/example/pkg2/")).containsExactlyElementsOf(names.stream()
                        .filter(name -> name.startsWith("com/example/pkg2/"))
                        .toList());
        assertThat(pool.under("nothing/")).isEmpty();
        for (String name : List.of("", "com/example/pkg2/", "é", "日", "com/example/pkg3/Name4", "nothing/", "~", "語")) {
            assertThat(pool.holdsUnder(name))
                    .as(name)
                    .isEqualTo(names.stream().anyMatch(each -> each.startsWith(name)));
        }
    }

}
