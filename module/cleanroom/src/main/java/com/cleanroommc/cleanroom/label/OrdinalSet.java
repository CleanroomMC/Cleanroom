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

import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * An element's labels as sorted ordinals. Immutable, and shared by elements with the same labels.
 * The {@link Set} of id strings is unmodifiable and built on first use.
 */
final class OrdinalSet<T> extends AbstractSet<Label<T>> {

    private final LabelableImpl<T> owner;
    private final int[] ordinals;
    private final int hash;

    private volatile @Nullable Set<String> names;

    OrdinalSet(LabelableImpl<T> owner, int[] ordinals) {
        this.owner = owner;
        this.ordinals = ordinals;
        int sum = 0;
        for (int ordinal : ordinals) {
            sum += owner.byOrdinal(ordinal).hashCode();
        }
        this.hash = sum;
    }

    static <T> OrdinalSet<T> join(OrdinalSet<T> a, OrdinalSet<T> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty() || a == b) {
            return a;
        }
        int[] left = a.ordinals;
        int[] right = b.ordinals;
        int[] out = new int[left.length + right.length];
        int size = 0;
        for (int i = 0, j = 0; i < left.length || j < right.length; size++) {
            int next = j == right.length || i < left.length && left[i] <= right[j] ? left[i] : right[j];
            if (i < left.length && left[i] == next) {
                i++;
            }
            if (j < right.length && right[j] == next) {
                j++;
            }
            out[size] = next;
        }
        return new OrdinalSet<>(a.owner, size == out.length ? out : Arrays.copyOf(out, size));
    }

    @Override
    public boolean contains(Object o) {
        return o instanceof Label<?> label
                && label.labelable() == owner
                && ordinals.length > 0
                && Arrays.binarySearch(ordinals, label.ordinal()) >= 0;
    }

    @Override
    public int size() {
        return ordinals.length;
    }

    @Override
    public boolean isEmpty() {
        return ordinals.length == 0;
    }

    @Override
    public Iterator<Label<T>> iterator() {
        return new Iterator<>() {

            private int at;

            @Override
            public boolean hasNext() {
                return at < ordinals.length;
            }

            @Override
            public Label<T> next() {
                if (at >= ordinals.length) {
                    throw new NoSuchElementException();
                }
                return owner.byOrdinal(ordinals[at++]);
            }

        };
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (other instanceof OrdinalSet<?> set) {
            return set.owner == owner && Arrays.equals(set.ordinals, ordinals);
        }
        return super.equals(other);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    boolean has(Label<T> label) {
        LabelableImpl.checkOwner(owner, label.labelable(), label);
        return ordinals.length > 0 && Arrays.binarySearch(ordinals, label.ordinal()) >= 0;
    }

    void forEachOrdinal(java.util.function.IntConsumer action) {
        for (int ordinal : ordinals) {
            action.accept(ordinal);
        }
    }

    Set<String> names() {
        Set<String> cached = names;
        if (cached != null) {
            return cached;
        }
        if (ordinals.length == 0) {
            names = Set.of();
            return Set.of();
        }
        String[] ids = new String[ordinals.length];
        for (int i = 0; i < ordinals.length; i++) {
            ids[i] = owner.byOrdinal(ordinals[i]).id().toString();
        }
        Set<String> view = Set.of(ids);
        names = view;
        return view;
    }

    /**
     * Shares one {@link OrdinalSet} instance among elements holding the same sorted label ordinals.
     */
    static final class Interner<T> {

        private final LabelableImpl<T> owner;
        private final ObjSet<OrdinalSet<T>> pool = ObjSet.create();

        Interner(LabelableImpl<T> owner) {
            this.owner = owner;
        }

        OrdinalSet<T> intern(IntList ordinals) {
            if (ordinals.isEmpty()) {
                return owner.emptySet();
            }
            int[] sorted = ordinals.toIntArray();
            Arrays.sort(sorted);
            int unique = 1;
            for (int i = 1; i < sorted.length; i++) {
                if (sorted[i] != sorted[unique - 1]) {
                    sorted[unique++] = sorted[i];
                }
            }
            int[] exact = unique == sorted.length ? sorted : Arrays.copyOf(sorted, unique);
            return pool.addOrGet(new OrdinalSet<>(owner, exact));
        }

    }

}
