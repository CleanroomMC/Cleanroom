/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.crafting;

import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import net.minecraft.item.ItemStack;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One of {@code FurnaceRecipes}' tables, keyed by stack instance in the order code put them. Every write through the
 * map lands in the live table and in the base table, so unification can always start again from what code registered.
 * {@link FurnaceLookup#install} replaces only the live table.
 * <p>
 * A live key can stand for base keys other than itself, because unification replaces inputs and outputs and folds
 * several into one. A write to such a key reaches every base key it stands for, so a recipe a mod removed or changed
 * stays so through later reloads and once unification is off.
 */
public final class FurnaceTable<V> extends AbstractMap<ItemStack, V> {

    private final Obj2ObjOrderedMap<ItemStack, V> base = Obj2ObjMap.linked();

    // Replaced whole on install, so a thread that iterates the previous table keeps a consistent copy
    private volatile Live<V> live = new Live<>(Map.of(), Map.of());

    /**
     * What code put in, without unification.
     */
    public Map<ItemStack, V> base() {
        return Collections.unmodifiableMap(base.asMap());
    }

    @Override
    public int size() {
        return live.table.size();
    }

    @Override
    public boolean containsKey(Object key) {
        return live.table.containsKey(key);
    }

    @Override
    public V get(Object key) {
        return live.table.get(key);
    }

    @Override
    public synchronized V put(ItemStack key, V value) {
        Live<V> into = live;
        boolean appended = !into.table.containsKey(key);
        write(into, key, value);
        V previous = into.table.put(key, value);
        if (appended) {
            FurnaceLookup.appended(this, key, value);
        } else if (!Objects.equals(previous, value)) {
            FurnaceLookup.invalidate();
        }
        return previous;
    }

    @Override
    public synchronized V remove(Object key) {
        Live<V> from = live;
        V previous = from.table.remove(key);
        forget(from, key);
        FurnaceLookup.invalidate();
        return previous;
    }

    @Override
    public synchronized void clear() {
        base.clear();
        live = new Live<>(Map.of(), Map.of());
        FurnaceLookup.invalidate();
    }

    @Override
    public Set<Entry<ItemStack, V>> entrySet() {
        return new AbstractSet<>() {

            @Override
            public Iterator<Entry<ItemStack, V>> iterator() {
                Live<V> from = live;
                Iterator<Entry<ItemStack, V>> entries = from.table.entrySet().iterator();
                return new Iterator<>() {

                    private Entry<ItemStack, V> last;

                    @Override
                    public boolean hasNext() {
                        return entries.hasNext();
                    }

                    @Override
                    public Entry<ItemStack, V> next() {
                        last = entries.next();
                        return new Tracked(from, last);
                    }

                    @Override
                    public void remove() {
                        synchronized (FurnaceTable.this) {
                            entries.remove();
                            forget(from, last.getKey());
                            FurnaceLookup.invalidate();
                        }
                    }

                };
            }

            @Override
            public int size() {
                return live.table.size();
            }

        };
    }

    synchronized Map<ItemStack, V> snapshot() {
        Map<ItemStack, V> current = live.table;
        if (current.isEmpty()) {
            return Map.of();
        }
        Obj2ObjOrderedMap<ItemStack, V> copy = Obj2ObjMap.linked(current.size());
        copy.putAll(current);
        return copy.asMap();
    }

    /**
     * @param origins the other base keys each live key represents
     */
    synchronized void install(Map<ItemStack, V> table, Map<ItemStack, List<ItemStack>> origins) {
        live = new Live<>(table, origins);
    }

    private void write(Live<V> into, ItemStack key, V value) {
        boolean known = base.containsKey(key);
        for (ItemStack origin : into.origins.getOrDefault(key, List.of())) {
            known |= base.computeIfPresent(origin, (_, _) -> value) != null;
        }
        if (!known || base.containsKey(key)) {
            base.put(key, value);
        }
    }

    /**
     * Outputs of several recipes can come from one base key, which goes with the last of them or when it's removed
     * itself.
     */
    private void forget(Live<V> from, Object key) {
        base.asMap().remove(key);
        List<ItemStack> origins = from.origins.remove(key);
        if (origins != null) {
            for (ItemStack origin : origins) {
                if (from.uses.decrementAndGet(origin) == 0 && !from.table.containsKey(origin)) {
                    base.remove(origin);
                }
            }
        }
    }

    private static final class Live<V> {

        private final Map<ItemStack, V> table;
        private final Map<ItemStack, List<ItemStack>> origins;
        // How many live keys stand for a base key
        private final Obj2IntMap<ItemStack> uses = Obj2IntMap.identity();

        Live(Map<ItemStack, V> table, Map<ItemStack, List<ItemStack>> origins) {
            Obj2ObjOrderedMap<ItemStack, V> copy = Obj2ObjMap.linked(table.size());
            copy.putAll(table);
            this.table = copy.asMap();
            Obj2ObjMap<ItemStack, List<ItemStack>> originsCopy = Obj2ObjMap.create(origins.size());
            originsCopy.putAll(origins);
            this.origins = originsCopy.asMap();
            origins.values().forEach(keys -> keys.forEach(uses::incrementAndGet));
        }

    }

    private final class Tracked extends SimpleEntry<ItemStack, V> {

        private final Live<V> from;
        private final Entry<ItemStack, V> entry;

        Tracked(Live<V> from, Entry<ItemStack, V> entry) {
            super(entry);
            this.from = from;
            this.entry = entry;
        }

        @Override
        public V setValue(V value) {
            synchronized (FurnaceTable.this) {
                super.setValue(value);
                write(from, entry.getKey(), value);
                V previous = from.table.put(entry.getKey(), value);
                FurnaceLookup.invalidate();
                return previous;
            }
        }

    }

}
