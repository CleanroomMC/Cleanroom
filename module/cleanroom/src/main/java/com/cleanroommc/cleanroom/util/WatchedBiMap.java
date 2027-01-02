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
import com.google.common.collect.ForwardingIterator;
import com.google.common.collect.ForwardingMap;
import com.google.common.collect.ForwardingMapEntry;
import com.google.common.collect.ForwardingSet;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Passes everything on to another map and runs an action after each write, also after one through its views, its
 * entries or its inverse.
 */
public final class WatchedBiMap<K, V> extends ForwardingMap<K, V> implements BiMap<K, V> {

    private final BiMap<K, V> map;
    private final Runnable written;

    public WatchedBiMap(BiMap<K, V> map, Runnable written) {
        this.map = map;
        this.written = written;
    }

    @Override
    public @Nullable V put(K key, V value) {
        V old = map.put(key, value);
        written.run();
        return old;
    }

    @Override
    public @Nullable V forcePut(K key, V value) {
        V old = map.forcePut(key, value);
        written.run();
        return old;
    }

    @Override
    public void putAll(Map<? extends K, ? extends V> entries) {
        map.putAll(entries);
        written.run();
    }

    @Override
    public @Nullable V remove(@Nullable Object key) {
        V old = map.remove(key);
        written.run();
        return old;
    }

    @Override
    public void clear() {
        map.clear();
        written.run();
    }

    @Override
    public BiMap<V, K> inverse() {
        return new WatchedBiMap<>(map.inverse(), written);
    }

    @Override
    public Set<K> keySet() {
        return new View<>(map.keySet());
    }

    @Override
    public Set<V> values() {
        return new View<>(map.values());
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        return new Entries(map.entrySet());
    }

    @Override
    protected BiMap<K, V> delegate() {
        return map;
    }

    private class View<E> extends ForwardingSet<E> {

        private final Set<E> set;

        private View(Set<E> set) {
            this.set = set;
        }

        @Override
        public Iterator<E> iterator() {
            Iterator<E> iterator = set.iterator();
            return new ForwardingIterator<>() {

                @Override
                public void remove() {
                    iterator.remove();
                    written.run();
                }

                @Override
                protected Iterator<E> delegate() {
                    return iterator;
                }

            };
        }

        @Override
        public boolean remove(@Nullable Object element) {
            boolean removed = set.remove(element);
            written.run();
            return removed;
        }

        @Override
        public boolean removeAll(Collection<?> elements) {
            return standardRemoveAll(elements);
        }

        @Override
        public boolean retainAll(Collection<?> elements) {
            return standardRetainAll(elements);
        }

        @Override
        public void clear() {
            set.clear();
            written.run();
        }

        @Override
        protected Set<E> delegate() {
            return set;
        }

    }

    private final class Entries extends View<Entry<K, V>> {

        private Entries(Set<Entry<K, V>> entries) {
            super(entries);
        }

        @Override
        public Iterator<Entry<K, V>> iterator() {
            Iterator<Entry<K, V>> iterator = super.iterator();
            return new ForwardingIterator<>() {

                @Override
                public Entry<K, V> next() {
                    Entry<K, V> entry = iterator.next();
                    return new ForwardingMapEntry<>() {

                        @Override
                        public V setValue(V value) {
                            V old = entry.setValue(value);
                            written.run();
                            return old;
                        }

                        @Override
                        protected Entry<K, V> delegate() {
                            return entry;
                        }

                    };
                }

                @Override
                protected Iterator<Entry<K, V>> delegate() {
                    return iterator;
                }

            };
        }

    }

}
