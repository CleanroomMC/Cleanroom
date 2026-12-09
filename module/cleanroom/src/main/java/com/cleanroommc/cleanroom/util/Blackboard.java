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

import com.google.common.collect.ForwardingMapEntry;
import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.Launch;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Launch-wide shared values.
 * <p>
 * Factories and update functions run atomically and should not block.
 * Stored values retain their identity and existing thread-safety guarantees.
 * <p>
 * The collection factories create synchronized, insertion-ordered collections.
 * Synchronize on the collection while iterating it, as with {@link Collections#synchronizedList(List)}.
 */
public final class Blackboard {

    private static final LegacyMap<String> BOARD = new LegacyMap<>();
    private static final Map<String, List<Consumer<Object>>> waiting = new HashMap<>();

    private Blackboard() { }

    public static <T> Key<T> key(Namespaced id, Class<T> type) {
        return new Key<>(Objects.requireNonNull(id, "id").toString(), type, null, null, null);
    }

    public static <E> Key<List<E>> list(Namespaced id, Class<E> element) {
        return new Key<>(Objects.requireNonNull(id, "id").toString(), List.class, element, null,
                () -> Collections.synchronizedList(new ArrayList<>()));
    }

    public static <E> Key<Set<E>> set(Namespaced id, Class<E> element) {
        return new Key<>(Objects.requireNonNull(id, "id").toString(), Set.class, element, null,
                () -> Collections.synchronizedSet(new LinkedHashSet<>()));
    }

    public static <K, V> Key<Map<K, V>> map(Namespaced id, Class<K> key, Class<V> value) {
        return new Key<>(Objects.requireNonNull(id, "id").toString(), Map.class, key, value,
                () -> Collections.synchronizedMap(new LinkedHashMap<>()));
    }

    @HideFromUserdev
    public static <T> Key<T> legacy(String name, Class<?> type) {
        return new Key<>(name, type, null, null, null);
    }

    @HideFromUserdev
    public static Map<String, Object> legacyView() {
        return BOARD;
    }

    private static LegacyMap<String> board() {
        if (Launch.blackboard != BOARD) {
            recover();
        }
        return BOARD;
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void recover() {
        List<Object> added = new ArrayList<>();
        List<Object> changed = new ArrayList<>();
        List<Runnable> notifications = new ArrayList<>();
        Set<Object> retained;
        Map<?, ?> replacement;
        synchronized (BOARD) {
            replacement = Launch.blackboard;
            if (replacement == BOARD) {
                return;
            }
            Launch.blackboard = BOARD;
            retained = new LinkedHashSet<>(BOARD.keySet());
            if (replacement != null) {
                for (var entry : replacement.entrySet()) {
                    Object key = entry.getKey();
                    Object value = entry.getValue();
                    if (!retained.remove(key)) {
                        added.add(key);
                    } else if (BOARD.get(key) != value) {
                        changed.add(key);
                    } else {
                        continue;
                    }
                    ((LegacyMap) BOARD).store(key, value);
                    var listeners = value == null ? null : waiting.remove(key);
                    if (listeners != null) {
                        notifications.add(() -> publish(key, value, listeners));
                    }
                }
            }
        }
        CleanroomLog.main()
                .error("Restored Launch.blackboard after replacement with {}. Added {}, changed {}, retained {}",
                        replacement == null ? "null" : replacement.getClass().getName(), added, changed, retained);
        notifications.forEach(Runnable::run);
    }

    /**
     * Claim listeners under the same lock as publication, then run mod code after releasing it.
     */
    private static <K, R> R change(Map<K, Object> board, K name, Function<Map<K, Object>, R> operation) {
        R result;
        Object value;
        List<Consumer<Object>> listeners;
        synchronized (board) {
            result = operation.apply(board);
            value = board.get(name);
            if (value == null || board != BOARD) {
                return result;
            }
            listeners = waiting.remove(name);
        }
        if (listeners != null) {
            publish(name, value, listeners);
        }
        return result;
    }

    private static void publish(Object name, Object value, List<Consumer<Object>> listeners) {
        for (var listener : listeners) {
            try {
                listener.accept(value);
            } catch (RuntimeException e) {
                CleanroomLog.main().error("Blackboard callback failed for '{}'", name, e);
            }
        }
    }

    public static final class Key<T> implements Supplier<@Nullable T> {

        private final String name;
        private final Class<?> type;
        private final @Nullable Class<?> element;
        private final @Nullable Class<?> valueType;
        private final @Nullable Supplier<? extends T> factory;

        private Key(String name, Class<?> type, @Nullable Class<?> element, @Nullable Class<?> valueType,
                @Nullable Supplier<? extends T> factory) {
            this.name = name;
            this.type = type;
            this.element = element;
            this.valueType = valueType;
            this.factory = factory;
        }

        public Key<T> defaultFactory(Supplier<? extends T> factory) {
            return new Key<>(name, type, element, valueType, Objects.requireNonNull(factory));
        }

        @Override
        public @Nullable T get() {
            var board = board();
            Object value;
            synchronized (board) {
                value = board.get(name);
            }
            return value == null ? null : checked(value);
        }

        public T require() {
            return find().orElseThrow(() -> new IllegalStateException("Missing blackboard entry '" + name + "'"));
        }

        public Optional<T> find() {
            return Optional.ofNullable(get());
        }

        public boolean isPresent() {
            return get() != null;
        }

        public T orElse(T fallback) {
            return find().orElse(fallback);
        }

        public T orElseGet(Supplier<? extends T> fallback) {
            return find().orElseGet(fallback);
        }

        public void ifPresent(Consumer<? super T> action) {
            find().ifPresent(action);
        }

        /**
         * Runs once on the calling thread if present, otherwise on the thread that publishes the value.
         * Values recovered from a replaced legacy map are delivered by the thread that detects the replacement.
         */
        public void whenAvailable(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            var board = board();
            Object value;
            synchronized (board) {
                value = board.get(name);
                if (value == null) {
                    waiting.computeIfAbsent(name, ignored -> new ArrayList<>()).add(v -> action.accept(checked(v)));
                    return;
                }
            }
            action.accept(checked(value));
        }

        public void set(T value) {
            checked(value);
            change(board(), name, map -> store(value));
        }

        public boolean setIfAbsent(T value) {
            checked(value);
            Object existing = change(board(), name, map -> {
                Object current = map.get(name);
                if (current == null) {
                    store(value);
                }
                return current;
            });
            if (existing == null) {
                return true;
            }
            checked(existing);
            return false;
        }

        public T getOrCreate() {
            if (factory == null) {
                throw new IllegalStateException("No default factory for '" + name + "'");
            }
            return getOrCreate(factory);
        }

        public T getOrCreate(Supplier<? extends T> supplier) {
            return checked(change(board(), name, map -> {
                Object current = map.get(name);
                return current != null ? current : store(supplier.get());
            }));
        }

        /**
         * Updates an existing entry, throwing if it is absent.
         */
        public T update(UnaryOperator<T> update) {
            return checked(change(board(), name, map -> {
                Object current = map.get(name);
                if (current == null) {
                    throw new IllegalStateException("Missing blackboard entry '" + name + "'");
                }
                return store(update.apply(typed(current)));
            }));
        }

        public void remove() {
            var board = board();
            synchronized (board) {
                board.remove(name);
            }
        }

        private T store(T value) {
            typed(value);
            BOARD.store(name, value);
            return value;
        }

        @SuppressWarnings("unchecked")
        private T typed(Object value) {
            check(type, Objects.requireNonNull(value, name));
            return (T) value;
        }

        /**
         * Checks a collection's elements too, which locks the collection. Never call this while holding the board,
         * as a thread iterating the collection may be waiting for the board.
         */
        private T checked(Object value) {
            T result = typed(value);
            if (element != null) {
                if (value instanceof Map<?, ?> map) {
                    map.forEach((k, v) -> {
                        check(element, k);
                        check(valueType, v);
                    });
                } else {
                    ((Iterable<?>) value).forEach(e -> check(element, e));
                }
            }
            return result;
        }

        private void check(Class<?> expected, @Nullable Object value) {
            if (value != null && !expected.isInstance(value)) {
                Class<?> actual = value.getClass();
                throw new ClassCastException("Blackboard entry '" + name + "' expects " + expected.getName() + " ("
                                + expected.getClassLoader() + ") but got " + actual.getName() + " ("
                                + actual.getClassLoader() + ")");
            }
        }

    }

    private static final class LegacyMap<K> extends HashMap<K, Object> {

        @Override
        public synchronized int size() {
            return super.size();
        }

        @Override
        public synchronized boolean isEmpty() {
            return super.isEmpty();
        }

        @Override
        public void putAll(Map<? extends K, ?> values) {
            values.forEach(this::put);
        }

        @Override
        public void replaceAll(BiFunction<? super K, ? super Object, ?> function) {
            Objects.requireNonNull(function);
            List<K> keys;
            synchronized (this) {
                keys = new ArrayList<>(super.keySet());
            }
            for (K key : keys) {
                change(this, key, ignored -> super.containsKey(key)
                                ? super.put(key, function.apply(key, super.get(key)))
                                : null);
            }
        }

        @Override
        public synchronized Object get(Object key) {
            return super.get(key);
        }

        @Override
        public synchronized Object getOrDefault(Object key, Object fallback) {
            return super.getOrDefault(key, fallback);
        }

        @Override
        public synchronized boolean containsValue(Object value) {
            return super.containsValue(value);
        }

        @Override
        public synchronized boolean containsKey(Object key) {
            return super.containsKey(key);
        }

        @Override
        public synchronized Object remove(Object key) {
            return super.remove(key);
        }

        @Override
        public synchronized boolean remove(Object key, Object value) {
            return super.remove(key, value);
        }

        @Override
        public synchronized void clear() {
            super.clear();
        }

        @Override
        public Object put(K key, Object value) {
            return change(this, key, ignored -> super.put(key, value));
        }

        @Override
        public Object putIfAbsent(K key, Object value) {
            return change(this, key, ignored -> super.putIfAbsent(key, value));
        }

        @Override
        public Object replace(K key, Object value) {
            return change(this, key, ignored -> super.replace(key, value));
        }

        @Override
        public boolean replace(K key, Object old, Object value) {
            return change(this, key, ignored -> super.replace(key, old, value));
        }

        @Override
        public Object computeIfAbsent(K key, Function<? super K, ?> function) {
            return change(this, key, ignored -> super.computeIfAbsent(key, function));
        }

        @Override
        public Object computeIfPresent(K key, BiFunction<? super K, ? super Object, ?> function) {
            return change(this, key, ignored -> super.computeIfPresent(key, function));
        }

        @Override
        public Object compute(K key, BiFunction<? super K, ? super Object, ?> function) {
            return change(this, key, ignored -> super.compute(key, function));
        }

        @Override
        public Object merge(K key, Object value, BiFunction<? super Object, ? super Object, ?> function) {
            return change(this, key, ignored -> super.merge(key, value, function));
        }

        @Override
        public void forEach(BiConsumer<? super K, ? super Object> action) {
            Map<K, Object> copy;
            synchronized (this) {
                copy = new HashMap<>(this);
            }
            copy.forEach(action);
        }

        @Override
        public Set<Entry<K, Object>> entrySet() {
            var entries = super.entrySet();
            return new AbstractSet<>() {

                @Override
                public int size() {
                    synchronized (LegacyMap.this) {
                        return entries.size();
                    }
                }

                @Override
                public Iterator<Entry<K, Object>> iterator() {
                    Iterator<Entry<K, Object>> iterator = entries.iterator();
                    return new Iterator<>() {

                        @Override
                        public boolean hasNext() {
                            return iterator.hasNext();
                        }

                        @Override
                        public Entry<K, Object> next() {
                            return new LiveEntry<>(LegacyMap.this, iterator.next());
                        }

                        @Override
                        public void remove() {
                            synchronized (LegacyMap.this) {
                                iterator.remove();
                            }
                        }

                    };
                }

            };
        }

        private void store(K key, Object value) {
            super.put(key, value);
        }

    }

    private static final class LiveEntry<K> extends ForwardingMapEntry<K, Object> {

        private final LegacyMap<K> board;
        private final Map.Entry<K, Object> entry;

        private LiveEntry(LegacyMap<K> board, Map.Entry<K, Object> entry) {
            this.board = board;
            this.entry = entry;
        }

        @Override
        public Object setValue(Object value) {
            return change(board, getKey(), ignored -> entry.setValue(value));
        }

        @Override
        protected Map.Entry<K, Object> delegate() {
            return entry;
        }

    }

}
