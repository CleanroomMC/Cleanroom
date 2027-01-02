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

import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * One read-only family of labels over one element type, owning one Strata category on the DATA basin.
 * Setup-time contributions and edits go through {@link Mutable}, handed out by
 * {@link com.cleanroommc.cleanroom.strata.event.StrataSetupEvent#labels}.
 * {@snippet lang = java:
 * static final Labelable<Widget> WIDGETS = Labelable.forRegistry("mymod:widget", WIDGET_REGISTRY)
 *         .flag("spinning", Widget::isSpinning)
 *         .sync()
 *         .build();
 * }
 */
public sealed interface Labelable<T> extends Namespaced permits LabelableImpl, Labelable.Mutable {

    static @Nullable Labelable<?> byId(Namespaced id) {
        return LabelableImpl.byId(id);
    }

    static Collection<Labelable<?>> all() {
        return LabelableImpl.all();
    }

    /**
     * Builder pre-wired for any {@link IForgeRegistry}: sets element type, reader, namer, universe, and {@code ?class=}
     * query from the registry.
     */
    static <T extends IForgeRegistryEntry<T>> Builder<T> forRegistry(String id, IForgeRegistry<T> registry) {
        return forRegistry(id, registry.getRegistrySuperType(), () -> registry);
    }

    /**
     * Lazy variant of {@link #forRegistry(String, IForgeRegistry)} that avoids initializing registries during static
     * class initialization.
     */
    static <T extends IForgeRegistryEntry<T>> Builder<T> forRegistry(String id, Class<T> type,
            Supplier<IForgeRegistry<T>> registry) {
        return new Builder<>(Identifier.parse(id), type, name -> LabelableImpl.registryEntry(registry.get(), name),
                entry -> String.valueOf(entry.getRegistryName()))
                .universe(() -> LabelableImpl.registryNames(registry.get()))
                .classOf(Object::getClass);
    }

    /**
     * Builder for a kind whose reader maps one canonical name to zero or one element.
     */
    static <T> Builder<T> of(String id, Class<T> type, Function<String, @Nullable T> reader,
            Function<T, String> namer) {
        return new Builder<>(Identifier.parse(id), type, reader, namer);
    }

    /**
     * Builder for a kind whose selector expands one value into zero or more elements (such as items with meta ranges
     * or partial block states).
     */
    static <T> Builder<T> selecting(String id, Class<T> type, Function<String, List<T>> selector,
            Function<T, String> namer) {
        return new Builder<>(Identifier.parse(id), type, selector, namer, true);
    }

    Class<T> type();

    /**
     * Interns the named handle without loading data, so it is safe in static initializers.
     */
    Label<T> label(String id);

    Label<T> label(Namespaced id);

    /**
     * Interned, unmodifiable set of labels on {@code element} in the live index. Zero allocation on lookup.
     */
    Set<Label<T>> labelSet(T element);

    /**
     * Cached, unmodifiable set of label id strings ({@code namespace:path}) on {@code element} in the live index.
     */
    Set<String> labels(T element);

    /**
     * The canonical name of {@code element}.
     */
    String name(T element);

    /**
     * Reads one element value or selector ({@code @ns}, {@code /regex/}, {@code ?query}) as a label file does.
     *
     * @throws JsonParseException when malformed or selecting nothing
     */
    List<T> read(String value);

    LabelIndex<T> live();

    Vein<LabelEntry<T>, LabelIndex<T>> vein();

    /**
     * Setup-time mutable handle obtained from {@code StrataSetupEvent.labels}. Throws {@link IllegalStateException}
     * once Strata freezes at the end of setup.
     */
    final class Mutable<T> implements Labelable<T> {

        final LabelableImpl<T> delegate;
        private final StrataRegistry registry;
        private final String modId;

        Mutable(LabelableImpl<T> delegate, StrataRegistry registry, String modId) {
            this.delegate = delegate;
            this.registry = registry;
            this.modId = modId;
        }

        /**
         * Adds a code-band contributor that runs on every bake, below all JSON files.
         *
         * @throws IllegalStateException once setup has frozen
         */
        public Mutable<T> contribute(Consumer<Editor<T>> action) {
            registry.contribute(modId, delegate.vein(), delegate.writes(action));
            return this;
        }

        /**
         * Adds an edits-band contributor that runs on every bake, above mod files and below world packs.
         *
         * @throws IllegalStateException once setup has frozen
         */
        public Mutable<T> edit(Consumer<Editor<T>> action) {
            registry.edit(modId, delegate.vein(), delegate.writes(action));
            return this;
        }

        @Override
        public String namespace() {
            return delegate.namespace();
        }

        @Override
        public String path() {
            return delegate.path();
        }

        @Override
        public Class<T> type() {
            return delegate.type();
        }

        @Override
        public Label<T> label(String id) {
            return delegate.label(id);
        }

        @Override
        public Label<T> label(Namespaced id) {
            return delegate.label(id);
        }

        @Override
        public Set<Label<T>> labelSet(T element) {
            return delegate.labelSet(element);
        }

        @Override
        public Set<String> labels(T element) {
            return delegate.labels(element);
        }

        @Override
        public String name(T element) {
            return delegate.name(element);
        }

        @Override
        public List<T> read(String value) {
            return delegate.read(value);
        }

        @Override
        public LabelIndex<T> live() {
            return delegate.live();
        }

        @Override
        public Vein<LabelEntry<T>, LabelIndex<T>> vein() {
            return delegate.vein();
        }

        @Override
        public String toString() {
            return "Mutable[" + delegate.id() + "]";
        }

    }

    /**
     * Adds and removes label entries during one bake.
     */
    final class Editor<T> {

        private final LabelableImpl<T> owner;
        private final List<Op<T>> ops = new ArrayList<>();
        private final Obj2ObjMap<Label<T>, LabelEntry.Builder<T>> open = Obj2ObjMap.create();

        Editor(LabelableImpl<T> owner) {
            this.owner = owner;
        }

        public LabelEntry.Builder<T> label(Label<T> label) {
            LabelableImpl.checkOwner(owner, label.labelable(), label);
            return open.computeIfAbsent(label, l -> {
                LabelEntry.Builder<T> builder = LabelEntry.builder(owner);
                ops.add(new Op<>(l, builder));
                return builder;
            });
        }

        public LabelEntry.Builder<T> label(Namespaced id) {
            return label(owner.label(id));
        }

        public LabelEntry.Builder<T> label(String id) {
            return label(owner.label(id));
        }

        public Editor<T> label(Label<T> label, Consumer<LabelEntry.Builder<T>> configure) {
            configure.accept(label(label));
            return this;
        }

        public Editor<T> label(Namespaced id, Consumer<LabelEntry.Builder<T>> configure) {
            configure.accept(label(id));
            return this;
        }

        public Editor<T> label(String id, Consumer<LabelEntry.Builder<T>> configure) {
            configure.accept(label(id));
            return this;
        }

        public Editor<T> remove(Label<T> label) {
            LabelableImpl.checkOwner(owner, label.labelable(), label);
            open.remove(label);
            ops.add(new Op<>(label, null));
            return this;
        }

        public Editor<T> remove(Namespaced id) {
            return remove(owner.label(id));
        }

        public Editor<T> remove(String id) {
            return remove(owner.label(id));
        }

        void flush(Vein.Entries<LabelEntry<T>> out) {
            for (Op<T> op : ops) {
                if (op.entry == null) {
                    out.remove(op.label.id());
                } else {
                    out.add(op.label.id(), op.entry.build());
                }
            }
        }

        private record Op<T>(Label<T> label, LabelEntry.@Nullable Builder<T> entry) { }

    }

    /**
     * Builds a {@link Labelable}. The factory methods take the required id, type, reader or selector, and namer.
     */
    final class Builder<T> {

        final Identifier id;
        final Class<T> type;
        final Function<String, List<T>> selector;
        final Function<T, String> namer;
        final Obj2ObjMap<String, Function<@Nullable String, Predicate<T>>> queries = Obj2ObjMap.create();
        final List<Vein<?, ?>> after = new ArrayList<>();

        @Nullable Supplier<? extends Collection<String>> universe;
        @Nullable Function<T, ?> keyFn;
        @Nullable Comparator<T> sorter;
        boolean sync;

        private Builder(Identifier id, Class<T> type, Function<String, @Nullable T> reader, Function<T, String> namer) {
            this.id = id;
            this.type = type;
            this.selector = name -> {
                T element = reader.apply(name);
                return element == null ? List.of() : List.of(element);
            };
            this.namer = namer;
        }

        private Builder(Identifier id, Class<T> type, Function<String, List<T>> selector, Function<T, String> namer,
                boolean ignored) {
            this.id = id;
            this.type = type;
            this.selector = selector;
            this.namer = namer;
        }

        public Builder<T> universe(Supplier<? extends Collection<String>> names) {
            this.universe = names;
            return this;
        }

        /**
         * Registers a zero-argument selector query {@code ?name}.
         */
        public Builder<T> flag(String name, Predicate<T> test) {
            return query(name, argument -> {
                if (argument != null) {
                    throw new JsonSyntaxException("Query '?" + name + "' takes no argument, got '" + argument + "'");
                }
                return test;
            });
        }

        /**
         * Registers a selector query {@code ?name} or {@code ?name=argument}.
         */
        public Builder<T> query(String name, Function<@Nullable String, Predicate<T>> query) {
            this.queries.put(name, query);
            return this;
        }

        /**
         * Registers {@code ?class=<binary name>} comparing class and interface names without loading classes.
         */
        public Builder<T> classOf(Function<T, @Nullable Class<?>> typeOf) {
            return query("class", name -> {
                if (name == null) {
                    throw new JsonSyntaxException("Expected '?class=<binary class name>'");
                }
                return element -> LabelableImpl.extendsNamed(typeOf.apply(element), name);
            });
        }

        /**
         * Index lookup key extractor; defaults to the element itself.
         */
        public Builder<T> key(Function<T, ?> key) {
            this.keyFn = key;
            return this;
        }

        public Builder<T> after(Vein<?, ?>... categories) {
            this.after.addAll(List.of(categories));
            return this;
        }

        /**
         * Sorts each label's elements after layer replay on the server.
         */
        public Builder<T> sort(Comparator<T> comparator) {
            this.sorter = comparator;
            return this;
        }

        public Builder<T> sync() {
            this.sync = true;
            return this;
        }

        public Labelable<T> build() {
            return new LabelableImpl<>(this, null);
        }

    }

}
