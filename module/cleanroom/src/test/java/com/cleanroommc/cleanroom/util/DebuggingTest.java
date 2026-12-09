/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DebuggingTest {

    @Test
    void relativelyOrderedSortsRespectingConstraintsAndIdTieBreak() {
        record Item(String id, Set<String> after, Set<String> before) implements RelativelyOrdered { }
        List<Item> items = List.of(new Item("c", Set.of("b"), Set.of()), new Item("a", Set.of(), Set.of("b")), new Item(
                        "d", Set.of(), Set.of()),
                new Item("b", Set.of(), Set.of()));
        List<Item> sorted = RelativelyOrdered.sort(items, "test");
        assertThat(sorted).extracting(Item::id).containsExactly("a", "b", "c", "d");
    }

}
