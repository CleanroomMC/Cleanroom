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

import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.vectra.internal.Hashing;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Which sources hold each resource, class files among them. An open-addressed table of three ints per entry, the name's
 * hash, the source's place in precedence order and the name's place in its pool, so no name is held twice.
 * Sources go in by precedence, and linear probing keeps one name's holders in that order.
 */
final class ResourceTable {

    private static final String CLASS = ".class";
    private static final int CLASS_HASH = CLASS.hashCode();
    private static final int CLASS_SHIFT = 31 * 31 * 31 * 31 * 31 * 31;

    private final List<SourceScan> sources;
    // Hash, the source's place + 1 or 0 for an empty slot, and the name's id << 1 with the low bit set for a class
    private final int[] table;
    private final int mask;

    ResourceTable(List<SourceScan> sources) {
        this.sources = sources;
        int count = sources.stream().mapToInt(scan -> scan.resources().size() + scan.classes().size()).sum();
        this.mask = (Integer.highestOneBit(Math.max(2, count + count / 2)) << 1) - 1;
        this.table = new int[(mask + 1) * 3];
        for (int place = 0; place < sources.size(); place++) {
            // Iterated, so each front-coded block is decoded once
            int id = 0;
            for (String name : sources.get(place).resources()) {
                add(name.hashCode(), place, id++ << 1);
            }
            id = 0;
            for (String type : sources.get(place).classes()) {
                // The hash of the name with ".class" on, without building it
                add(type.hashCode() * CLASS_SHIFT + CLASS_HASH, place, id++ << 1 | 1);
            }
        }
    }

    /**
     * The source the resource comes from, or null when none holds it.
     */
    @Nullable
    SourceScan first(String name) {
        int hash = name.hashCode();
        for (int slot = Hashing.mix(hash) & mask; table[slot * 3 + 1] != 0; slot = slot + 1 & mask) {
            if (table[slot * 3] == hash && holds(slot, name)) {
                return sources.get(table[slot * 3 + 1] - 1);
            }
        }
        return null;
    }

    /**
     * Every source holding the resource, by precedence.
     */
    List<SourceScan> all(String name) {
        int hash = name.hashCode();
        List<SourceScan> holders = new ArrayList<>(1);
        for (int slot = Hashing.mix(hash) & mask; table[slot * 3 + 1] != 0; slot = slot + 1 & mask) {
            if (table[slot * 3] == hash && holds(slot, name)) {
                SourceScan scan = sources.get(table[slot * 3 + 1] - 1);
                if (holders.isEmpty() || holders.getLast() != scan) {
                    holders.add(scan);
                }
            }
        }
        return holders;
    }

    private void add(int hash, int place, int id) {
        int slot = Hashing.mix(hash) & mask;
        while (table[slot * 3 + 1] != 0) {
            slot = slot + 1 & mask;
        }
        table[slot * 3] = hash;
        table[slot * 3 + 1] = place + 1;
        table[slot * 3 + 2] = id;
    }

    private boolean holds(int slot, String name) {
        SourceScan scan = sources.get(table[slot * 3 + 1] - 1);
        int id = table[slot * 3 + 2];
        if ((id & 1) == 0) {
            return scan.resources().matches(id >>> 1, name);
        }
        return name.endsWith(CLASS) && scan.classes().matches(id >>> 1, name, name.length() - CLASS.length());
    }

}
