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

import com.google.common.collect.BiMap;
import com.google.common.collect.HashBiMap;
import org.junit.jupiter.api.Test;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

public class WatchedBiMapTest {

    private final BiMap<Integer, String> map = HashBiMap.create();

    private int writes;

    private final BiMap<Integer, String> watched = new WatchedBiMap<>(map, () -> writes++);

    private void counts(Consumer<BiMap<Integer, String>> write) {
        map.clear();
        map.putAll(Map.of(1, "a", 2, "b", 3, "c"));
        int before = writes;
        write.accept(watched);
        assertThat(writes).isGreaterThan(before);
        assertThat(map).isNotEqualTo(Map.of(1, "a", 2, "b", 3, "c"));
        assertThat(watched).isEqualTo(map);
    }

    private static void removeFirst(Iterator<?> iterator) {
        iterator.next();
        iterator.remove();
    }

    @Test
    void everyWayToWriteIsSeen() {
        counts(it -> it.put(4, "d"));
        counts(it -> it.forcePut(4, "a"));
        counts(it -> it.putAll(Map.of(4, "d")));
        counts(it -> it.remove(1));
        counts(it -> it.remove(1, "a"));
        counts(it -> it.replace(1, "z"));
        counts(it -> it.computeIfAbsent(4, _ -> "d"));
        counts(it -> it.replaceAll((_, value) -> value + value));
        counts(BiMap::clear);
        counts(it -> it.inverse().remove("a"));
        counts(it -> it.inverse().inverse().remove(1));
        counts(it -> it.keySet().remove(1));
        counts(it -> it.keySet().removeIf(key -> key == 1));
        counts(it -> it.keySet().retainAll(List.of(1)));
        counts(it -> it.values().removeAll(List.of("a")));
        counts(it -> it.values().clear());
        counts(it -> removeFirst(it.values().iterator()));
        counts(it -> removeFirst(it.entrySet().iterator()));
        counts(it -> it.entrySet().iterator().next().setValue("z"));
    }

}
