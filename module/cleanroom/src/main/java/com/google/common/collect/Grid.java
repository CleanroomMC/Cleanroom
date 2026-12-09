/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.google.common.collect;

import com.cleanroommc.cleanroom.boot.util.Boot;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Every combination of some keys' values, each with a cell.
 * <p>
 * A combination is an int that packs the position of each key's value, with the last key in the lowest bits.
 * Each key takes as many bits as its value count needs, so reading or changing one value is a shift and a mask,
 * and {@code cells} has unused slots where a value count isn't a power of two.
 * <p>
 * It is in this package because {@link ImmutableMap}'s constructor is package-private.
 *
 * @param <T> what each combination leads to
 */
@Boot
@NullMarked
public final class Grid<K, V, T> {

    private final ImmutableSet<K> keySet;
    private final Object[] keys;
    private final Object[][] values;
    private final int[] shifts;
    private final int[] masks;
    private final @Nullable Object[] cells;

    /**
     * @param keys distinct keys
     * @param valuesOf each key's distinct values, read once per key
     */
    public Grid(Collection<K> keys, Function<K, ? extends Collection<? extends V>> valuesOf) {
        this.keySet = ImmutableSet.copyOf(keys);
        this.keys = this.keySet.toArray();
        this.values = new Object[this.keys.length][];
        int i = 0;
        for (K key : this.keySet) {
            this.values[i++] = valuesOf.apply(key).toArray();
        }
        this.shifts = new int[this.keys.length];
        this.masks = new int[this.keys.length];
        int shift = 0;
        for (i = this.keys.length - 1; i >= 0; i--) {
            int bits = Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(this.values[i].length - 1, 0));
            this.shifts[i] = shift;
            this.masks[i] = (1 << bits) - 1;
            shift += bits;
        }
        this.cells = new Object[1 << shift];
    }

    /**
     * Identity goes first, as block properties recompute their hash codes on each call and there are few entries.
     */
    private static int find(Object[] array, @Nullable Object wanted) {
        for (int i = 0; i < array.length; i++) {
            if (array[i] == wanted) {
                return i;
            }
        }
        for (int i = 0; i < array.length; i++) {
            if (array[i].equals(wanted)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Makes every cell, with the last key's value changing fastest.
     *
     * @param make makes a cell from its combination
     * @return the cells in the order they were made
     */
    public ImmutableList<T> fill(Function<Position<K, V>, ? extends T> make) {
        int count = 1;
        for (Object[] each : this.values) {
            count *= each.length;
        }
        ImmutableList.Builder<T> made = ImmutableList.builderWithExpectedSize(count);
        int at = 0;
        for (int i = 0; i < count; i++) {
            T cell = make.apply(new Position<>(this, at));
            this.cells[at] = cell;
            made.add(cell);
            at = this.next(at);
        }
        return made.build();
    }

    public ImmutableSet<K> keys() {
        return this.keySet;
    }

    private int next(int at) {
        int next = at;
        for (int i = this.keys.length - 1; i >= 0; i--) {
            int value = next >>> this.shifts[i] & this.masks[i];
            if (value + 1 < this.values[i].length) {
                return next + (1 << this.shifts[i]);
            }
            next -= value << this.shifts[i];
        }
        return next;
    }

    /**
     * One combination as a map from each key to its value, in the order of the grid's keys.
     * Its entry set and values are made on each call, as maps of every block state would otherwise keep them.
     */
    public static final class Position<K, V> extends ImmutableMap<K, V> {

        private final transient Grid<K, V, ?> grid;
        private final transient int at;

        private Position(Grid<K, V, ?> grid, int at) {
            this.grid = grid;
            this.at = at;
        }

        /**
         * The cell where {@code key} has {@code value} and the other keys keep theirs.
         *
         * @param key one of the map's keys
         * @return null when the key can't have that value
         */
        public @Nullable Object with(Object key, Object value) {
            Grid<K, V, ?> grid = this.grid;
            int i = find(grid.keys, key);
            int to = find(grid.values[i], value);
            return to < 0 ? null : grid.cells[this.at & ~(grid.masks[i] << grid.shifts[i]) | to << grid.shifts[i]];
        }

        @Override
        public @Nullable V get(@Nullable Object key) {
            int i = find(this.grid.keys, key);
            return i < 0 ? null : this.value(i);
        }

        @Override
        public int size() {
            return this.grid.keys.length;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void forEach(BiConsumer<? super K, ? super V> action) {
            for (int i = 0; i < this.grid.keys.length; i++) {
                action.accept((K) this.grid.keys[i], this.value(i));
            }
        }

        @Override
        public ImmutableSet<K> keySet() {
            return this.grid.keySet;
        }

        @Override
        public ImmutableSet<Entry<K, V>> entrySet() {
            return this.createEntrySet();
        }

        @Override
        public ImmutableCollection<V> values() {
            return this.createValues();
        }

        @Override
        ImmutableSet<K> createKeySet() {
            return this.grid.keySet;
        }

        @Override
        @SuppressWarnings("unchecked")
        ImmutableSet<Entry<K, V>> createEntrySet() {
            Entry<K, V>[] entries = new Entry[this.size()];
            for (int i = 0; i < entries.length; i++) {
                entries[i] = Maps.immutableEntry((K) this.grid.keys[i], this.value(i));
            }
            return new ImmutableMapEntrySet.RegularEntrySet<>(this, entries);
        }

        @Override
        ImmutableCollection<V> createValues() {
            ImmutableList.Builder<V> values = ImmutableList.builderWithExpectedSize(this.size());
            for (int i = 0; i < this.size(); i++) {
                values.add(this.value(i));
            }
            return values.build();
        }

        @Override
        boolean isPartialView() {
            return false;
        }

        @SuppressWarnings("unchecked")
        private V value(int i) {
            return (V) this.grid.values[i][this.at >>> this.grid.shifts[i] & this.grid.masks[i]];
        }

    }

}
