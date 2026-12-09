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

import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;

import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;

/**
 * The keys of two states, sorted by what happened to them. It holds no values, so keeping it doesn't keep either state.
 *
 * @param added     the keys only the new state holds, in its order
 * @param removed   the keys only the old state holds, in its order
 * @param changed   the keys both hold with different values, in the new state's order
 * @param unchanged the keys both hold with equal values, in the new state's order
 */
public record KeyDiff<K>(ObjOrderedSet<K> added,
        ObjOrderedSet<K> removed,
        ObjOrderedSet<K> changed,
        ObjOrderedSet<K> unchanged) {

    /**
     * Compares the values of each key with {@code equals}, or by content for arrays.
     */
    public static <K> KeyDiff<K> of(Map<K, ?> before, Map<K, ?> after) {
        return of(before, after, Objects::deepEquals);
    }

    /**
     * Compares the values of each key that both hold with {@code same}, which takes the old value first.
     */
    public static <K, V> KeyDiff<K> of(Map<K, ? extends V> before, Map<K, ? extends V> after,
            BiPredicate<? super V, ? super V> same) {
        ObjOrderedSet.Builder<K> added = ObjOrderedSet.builder();
        ObjOrderedSet.Builder<K> removed = ObjOrderedSet.builder();
        ObjOrderedSet.Builder<K> changed = ObjOrderedSet.builder();
        ObjOrderedSet.Builder<K> unchanged = ObjOrderedSet.builder();
        after.forEach((key, value) -> {
            if (!before.containsKey(key)) {
                added.add(key);
            } else if (same.test(before.get(key), value)) {
                unchanged.add(key);
            } else {
                changed.add(key);
            }
        });
        for (K key : before.keySet()) {
            if (!after.containsKey(key)) {
                removed.add(key);
            }
        }
        return new KeyDiff<>(added.build(), removed.build(), changed.build(), unchanged.build());
    }

    /**
     * Tells keys apart by identity, so an equal key that is another object counts as added or removed. No key is
     * changed.
     */
    public static <K> KeyDiff<K> ofIdentity(Iterable<? extends K> before, Iterable<? extends K> after) {
        ObjOrderedSet<K> added = ObjOrderedSet.identity();
        ObjOrderedSet<K> removed = ObjOrderedSet.identity();
        ObjOrderedSet<K> unchanged = ObjOrderedSet.identity();
        before.forEach(removed::add);
        for (K key : after) {
            (removed.remove(key) || unchanged.contains(key) ? unchanged : added).add(key);
        }
        return new KeyDiff<>(ObjOrderedSet.copyOf(added), ObjOrderedSet.copyOf(removed), ObjOrderedSet.of(),
                ObjOrderedSet.copyOf(unchanged));
    }

    /**
     * @return whether both states hold the same keys with equal values
     */
    public boolean isEmpty() {
        return added.isEmpty() && removed.isEmpty() && changed.isEmpty();
    }

}
