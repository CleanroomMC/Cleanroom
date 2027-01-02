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

import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.Merged;
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.JsonParseException;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Backing implementation of {@link Labelable}. Hidden from userdev so internal hooks (such as {@code StrataSetupEvent}
 * opening a {@link Labelable.Mutable} handle) stay out of the public {@link Labelable} contract.
 */
public final class LabelableImpl<T> implements Labelable<T> {

    private static final Obj2ObjMap<Identifier, LabelableImpl<?>> KINDS = Obj2ObjMap.concurrent();
    private static final Marshal<List<String>> NAMES = Marshal.of(new Marshal.Type<>() { });
    private static final Marshal<LabelIndex.Synced> SYNCED = Marshal.of((out, label) -> out.write(label.names(), NAMES)
                    .write(label.trimmed(), NAMES),
            in -> new LabelIndex.Synced(in.read(NAMES), in.read(NAMES)));

    private static volatile ClassValue<DispatchSlot> dispatch = newDispatch();

    private final Identifier id;
    private final Class<T> type;
    private final Function<String, List<T>> selector;
    private final Function<T, String> namer;
    private final @Nullable UnaryOperator<String> widen;
    private final boolean tests;
    private final Supplier<Layout<T>> layouts;
    private final @Nullable UnaryOperator<T> current;
    private final Function<Set<Namespaced>, BiFunction<Namespaced, Obj2ObjOrderedMap<String, T>, Obj2ObjOrderedMap<String, T>>> arranger;
    private final LabelCodec<T> codec;
    private final String translationPrefix;
    private final Obj2ObjMap<Identifier, Label<T>> interned = Obj2ObjMap.concurrent();
    private final Obj2ObjMap<String, Label<T>> byString = Obj2ObjMap.concurrent();
    private final OrdinalSet<T> emptySet;
    private final Vein<LabelEntry<T>, LabelIndex<T>> category;
    // Remembers client-registered tagged stacks across remove/re-add syncs
    private final Obj2ObjMap<Namespaced, Map<String, T>> clientTagged = Obj2ObjMap.concurrent();

    @SuppressWarnings("unchecked") private volatile Label<T>[] byOrdinal = new Label[0];
    private int count;
    private volatile @Nullable CompletableFuture<LabelResolver<T>> capture;

    LabelableImpl(Builder<T> builder, @Nullable Internal<T> internal) {
        this.id = builder.id;
        this.type = builder.type;
        this.selector = builder.selector;
        this.namer = builder.namer;
        this.widen = internal == null ? null : internal.widen;
        this.tests = internal != null && internal.tests;
        this.layouts = internal != null && internal.layout != null
                ? internal.layout
                : keyed(builder.keyFn != null ? builder.keyFn : Function.identity());
        this.current = internal == null ? null : internal.current;
        if (internal != null && internal.arranger != null) {
            this.arranger = internal.arranger;
        } else if (builder.sorter != null) {
            Comparator<T> comparator = builder.sorter;
            this.arranger = _ -> (_, elements) -> {
                if (elements.size() < 2) {
                    return elements;
                }
                List<Map.Entry<String, T>> sorted = new ArrayList<>(elements.asMap().entrySet());
                sorted.sort((a, b) -> comparator.compare(a.getValue(), b.getValue()));
                Obj2ObjOrderedMap<String, T> out = Obj2ObjMap.linked(sorted.size());
                for (Map.Entry<String, T> entry : sorted) {
                    out.put(entry.getKey(), entry.getValue());
                }
                return out;
            };
        } else {
            this.arranger = _ -> (_, elements) -> elements;
        }
        this.codec = new LabelCodec<>(id, selector, namer, builder.universe, Obj2ObjMap.copyOf(builder.queries), tests);
        this.emptySet = new OrdinalSet<>(this, new int[0]);
        boolean vanilla = id.namespace().equals("minecraft");
        String path = vanilla ? id.path() : id.namespace() + '/' + id.path();
        this.translationPrefix = "label." + path.replace('/', '.') + '.';
        Vein.Builder<LabelEntry<T>, LabelIndex<T>, LabelIndex<T>> veinBuilder = Vein
                .server("labels/" + path, Decoder.json(FileSchema.FIRST, codec::decode))
                .merge(this::bake)
                .empty(LabelIndex.empty(this))
                .check((index, problems) -> {
                    problems.addAll(index.problems());
                    return index;
                })
                .after(builder.after.toArray(Vein<?, ?>[]::new));
        if (internal != null) {
            for (Consumer<Editor<T>> action : internal.entries) {
                veinBuilder.entries(writes(action));
            }
            for (Consumer<Editor<T>> action : internal.edits) {
                veinBuilder.edits(writes(action));
            }
        }
        if (builder.sync) {
            veinBuilder.sync(SyncSchema.version(1, NAMES)
                            .then(2, SYNCED, names -> new LabelIndex.Synced(names, List.of()))
                            .keyed(LabelIndex::synced, this::rebuild));
        }
        this.category = veinBuilder.build();
        if (KINDS.putIfAbsent(id, this) != null) {
            throw new IllegalStateException("Labelable '" + id + "' is built twice");
        }
        dispatch = newDispatch();
    }

    /**
     * Opens a setup-time mutable handle for {@code StrataSetupEvent.labels}.
     */
    public static <T> Labelable.Mutable<T> open(Labelable<T> labelable, StrataRegistry registry, String modId) {
        return new Mutable<>(unwrap(labelable), registry, modId);
    }

    /**
     * Whether a canonical element name carries an NBT test suffix.
     */
    public static boolean isTested(String name) {
        return ItemSupport.isTested(name);
    }

    /**
     * Used by {@code Labels.of(T)} and {@code Labels.has(String, T)}. Resolves the most specific registered
     * {@link Labelable} matching {@code element}'s runtime class.
     */
    @SuppressWarnings("unchecked")
    static <T> LabelableImpl<T> forElement(T element) {
        DispatchSlot slot = dispatch.get(element.getClass());
        if (slot.error != null) {
            throw new IllegalStateException(slot.error);
        }
        return (LabelableImpl<T>) slot.owner;
    }

    static @Nullable Labelable<?> byId(Namespaced id) {
        return KINDS.get(Identifier.of(id));
    }

    static Collection<Labelable<?>> all() {
        return KINDS.valueStream().<Labelable<?>>map(kind -> kind).toList();
    }

    static void checkOwner(Labelable<?> expected, Labelable<?> actual, Object target) {
        if (unwrap(expected) != unwrap(actual)) {
            throw new IllegalArgumentException(target + " belongs to " + actual + ", not " + expected);
        }
    }

    static <T> LabelableImpl<T> unwrap(Labelable<T> labelable) {
        return switch (labelable) {
            case LabelableImpl<T> impl -> impl;
            case Mutable<T> mutable -> mutable.delegate;
        };
    }

    static <V extends IForgeRegistryEntry<V>> @Nullable V registryEntry(IForgeRegistry<V> registry, String name) {
        ResourceLocation id = new ResourceLocation(name);
        return registry.containsKey(id) ? registry.getValue(id) : null;
    }

    static List<String> registryNames(IForgeRegistry<?> registry) {
        Set<ResourceLocation> keys = registry.getKeys();
        List<String> out = new ArrayList<>(keys.size());
        for (Namespaced key : keys) {
            out.add(key.toString());
        }
        return out;
    }

    static boolean extendsNamed(@Nullable Class<?> type, String name) {
        if (type == null) {
            return false;
        }
        if (type.getName().equals(name) || extendsNamed(type.getSuperclass(), name)) {
            return true;
        }
        for (Class<?> each : type.getInterfaces()) {
            if (extendsNamed(each, name)) {
                return true;
            }
        }
        return false;
    }

    private static ClassValue<DispatchSlot> newDispatch() {
        return new ClassValue<>() {

            @Override
            protected DispatchSlot computeValue(Class<?> cls) {
                List<LabelableImpl<?>> best = new ArrayList<>(2);
                for (LabelableImpl<?> candidate : KINDS.valueStream().toList()) {
                    if (!candidate.type.isAssignableFrom(cls)) {
                        continue;
                    }
                    boolean subsumed = false;
                    for (int i = best.size() - 1; i >= 0; i--) {
                        LabelableImpl<?> existing = best.get(i);
                        if (existing.type.isAssignableFrom(candidate.type) && existing.type != candidate.type) {
                            best.remove(i);
                        } else if (candidate.type.isAssignableFrom(existing.type) && existing.type != candidate.type) {
                            subsumed = true;
                            break;
                        }
                    }
                    if (!subsumed) {
                        best.add(candidate);
                    }
                }
                if (best.size() > 1) {
                    return new DispatchSlot(null, "Multiple labelables match " + cls.getName() + ": " + best);
                }
                if (best.isEmpty()) {
                    return new DispatchSlot(null, "No labelable registered for " + cls.getName());
                }
                return new DispatchSlot(best.getFirst(), null);
            }

        };
    }

    private static <T> Supplier<Layout<T>> keyed(Function<T, ?> key) {
        return () -> new Layout<>() {

            private final Obj2ObjMap<Object, IntList> ordinals = Obj2ObjMap.create();

            @Override
            public void add(String name, T element, int ordinal) {
                ordinals.computeIfAbsent(key.apply(element), _ -> IntList.create(2)).add(ordinal);
            }

            @Override
            public Lookup<T> build(OrdinalSet.Interner<T> sets) {
                Obj2ObjMap<Object, OrdinalSet<T>> found = Obj2ObjMap.create(ordinals.size());
                ordinals.forEach((k, v) -> found.put(k, sets.intern(v)));
                OrdinalSet<T> none = sets.intern(IntList.create());
                return element -> {
                    OrdinalSet<T> set = found.get(key.apply(element));
                    return set == null ? none : set;
                };
            }

        };
    }

    @Override
    public String namespace() {
        return id.namespace();
    }

    @Override
    public String path() {
        return id.path();
    }

    @Override
    public Class<T> type() {
        return type;
    }

    @Override
    public Label<T> label(String id) {
        Label<T> cached = byString.get(id);
        if (cached != null) {
            return cached;
        }
        Label<T> resolved = label(Identifier.parse(id));
        byString.putIfAbsent(id, resolved);
        return resolved;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Label<T> label(Namespaced id) {
        if (id instanceof Label<?> existing && existing.labelable() == this) {
            return (Label<T>) existing;
        }
        Identifier key = Identifier.of(id);
        Label<T> cached = interned.get(key);
        return cached != null ? cached : intern(key);
    }

    @Override
    public Set<Label<T>> labelSet(T element) {
        return live().of(element);
    }

    @Override
    public Set<String> labels(T element) {
        return live().labelNames(element);
    }

    @Override
    public String name(T element) {
        return namer.apply(element);
    }

    @Override
    public List<T> read(String value) {
        return codec.read(value);
    }

    @Override
    public LabelIndex<T> live() {
        return category.live();
    }

    @Override
    public Vein<LabelEntry<T>, LabelIndex<T>> vein() {
        return category;
    }

    @Override
    public String toString() {
        return "Labelable[" + id + "]";
    }

    Identifier id() {
        return id;
    }

    String translationPrefix() {
        return translationPrefix;
    }

    Label<T> byOrdinal(int ordinal) {
        return byOrdinal[ordinal];
    }

    OrdinalSet<T> emptySet() {
        return emptySet;
    }

    Layout<T> layout() {
        return layouts.get();
    }

    @Nullable
    UnaryOperator<T> current() {
        return current;
    }

    @Nullable
    UnaryOperator<String> widen() {
        return widen;
    }

    boolean tests() {
        return tests;
    }

    Function<String, List<T>> selector() {
        return selector;
    }

    LabelEntry.Elements<T> valueOf(T element) {
        String name = namer.apply(element);
        return LabelEntry.Elements.of(name, List.of(element), List.of(name));
    }

    LabelEntry.Elements<T> testedValue(T element, NbtTest test) {
        if (!tests) {
            throw new IllegalArgumentException(this + " does not support NBT tests");
        }
        return codec.element(namer.apply(element) + test);
    }

    LabelEntry.Elements<T> element(String value) {
        return codec.element(value);
    }

    Consumer<Vein.Entries<LabelEntry<T>>> writes(Consumer<Editor<T>> action) {
        return out -> {
            Editor<T> editor = new Editor<>(this);
            action.accept(editor);
            editor.flush(out);
        };
    }

    synchronized CompletableFuture<LabelResolver<T>> capture() {
        CompletableFuture<LabelResolver<T>> armed = capture;
        if (armed == null || armed.isDone()) {
            armed = new CompletableFuture<>();
            capture = armed;
        }
        return armed;
    }

    synchronized void release(CompletableFuture<LabelResolver<T>> armed) {
        if (capture == armed) {
            capture = null;
        }
    }

    LabelIndex<T> bake(Map<Namespaced, Merged<List<Deposit<LabelEntry<T>>>>> layered, long stamp) {
        LabelResolver<T> resolver = new LabelResolver<>(this, layered, arranger.apply(layered.keySet()));
        Obj2ObjOrderedMap<Namespaced, Obj2ObjOrderedMap<String, T>> resolved = Obj2ObjMap.linked(layered.size());
        resolver.order().forEach(resolver::resolve);
        for (Namespaced label : layered.keySet()) {
            resolved.put(label, resolver.resolve(label));
        }
        for (Namespaced label : layered.keySet()) {
            if (!label.namespace().equals(Labels.SHARED)
                    && layered.containsKey(new Identifier(Labels.SHARED, label.path()))) {
                resolver.problem(label,
                        "#" + label + " repeats the shared #" + Labels.SHARED + ":" + label.path()
                                + ". Add to the shared label instead");
            }
        }
        LabelIndex<T> index = new LabelIndex<>(this, resolved, resolver.trimmed(), resolver.problems(), stamp);
        // Only /strata check supplies the requested explanation
        // Ignore concurrent reloads
        if (StrataPipeline.checking()) {
            CompletableFuture<LabelResolver<T>> armed = capture;
            if (armed != null) {
                armed.complete(resolver);
                release(armed);
            }
        }
        return index;
    }

    private LabelIndex<T> bake(List<Deposit<LabelEntry<T>>> entries) {
        long stamp = -1;
        for (Deposit<LabelEntry<T>> entry : entries) {
            long written = entry.value() == null ? -1 : entry.value().stamp();
            if (written >= 0) {
                stamp = stamp < 0 ? written : Math.min(stamp, written);
            }
        }
        return bake(StrataMerge.layered(category.toString(), entries), stamp);
    }

    LabelIndex<T> rebuild(Obj2ObjOrderedMap<Namespaced, LabelIndex.Synced> synced) {
        Obj2ObjOrderedMap<Namespaced, Obj2ObjOrderedMap<String, T>> resolved = Obj2ObjMap.linked(synced.size());
        Obj2ObjMap<Namespaced, Obj2ObjOrderedMap<String, T>> trimmed = Obj2ObjMap.create();
        LabelIndex<T> own = category.live(Side.CLIENT);
        synced.forEach((label, entry) -> {
            Map<String, T> tagged = rememberTagged(own, label);
            resolved.put(label, readSynced(label, entry.names(), tagged));
            if (!entry.trimmed().isEmpty()) {
                trimmed.put(label, readSynced(label, entry.trimmed(), tagged));
            }
        });
        return new LabelIndex<>(this, resolved, trimmed, List.of(), Long.MAX_VALUE);
    }

    private Map<String, T> rememberTagged(LabelIndex<T> own, Namespaced label) {
        Map<String, T> remembered = clientTagged.get(label);
        Label<T> handle = label(label);
        List<T> values = own.values(handle);
        if (!values.isEmpty()) {
            List<String> names = own.namesOf(handle);
            for (int i = 0; i < values.size(); i++) {
                T val = values.get(i);
                if (ItemSupport.tagged(val)) {
                    if (remembered == null) {
                        remembered = Obj2ObjMap.<String, T>concurrent().asMap();
                        Map<String, T> raced = clientTagged.putIfAbsent(label, remembered);
                        if (raced != null) {
                            remembered = raced;
                        }
                    }
                    remembered.put(names.get(i), val);
                }
            }
        }
        return remembered == null ? Map.of() : remembered;
    }

    private Obj2ObjOrderedMap<String, T> readSynced(Namespaced label, List<String> names, Map<String, T> tagged) {
        Obj2ObjOrderedMap<String, T> elements = Obj2ObjMap.linked(names.size());
        for (String name : names) {
            T own = tagged.get(name);
            if (own != null) {
                elements.putIfAbsent(name, own);
                continue;
            }
            try {
                List<T> read = selector.apply(name);
                if (read.size() == 1) {
                    elements.putIfAbsent(name, read.getFirst());
                    continue;
                }
            } catch (JsonParseException ignored) {
                // Logged below
            }
            CleanroomLog.labels()
                    .warn("[{}] Skipping '{}' in #{} from the server, which this client can't read", id, name, label);
        }
        return elements;
    }

    private synchronized Label<T> intern(Identifier key) {
        Label<T> existing = interned.get(key);
        if (existing != null) {
            return existing;
        }
        Label<T> created = new Label<>(this, key, count);
        Label<T>[] grown = byOrdinal;
        if (count == grown.length) {
            grown = Arrays.copyOf(grown, Math.max(16, count * 2));
        }
        grown[count++] = created;
        byOrdinal = grown;
        interned.put(key, created);
        return created;
    }

    interface Layout<T> {

        void add(String name, T element, int ordinal);

        Lookup<T> build(OrdinalSet.Interner<T> sets);

    }

    @FunctionalInterface
    interface Lookup<T> {

        OrdinalSet<T> of(T element);

        default boolean has(T element, Label<T> label) {
            return of(element).has(label);
        }

        default OrdinalSet<T> plain(T element) {
            return of(element);
        }

        default @Nullable String test(T element, Label<T> label) {
            return null;
        }

    }

    private record DispatchSlot(@Nullable LabelableImpl<?> owner, @Nullable String error) { }

    static final class Internal<T> {

        final List<Consumer<Editor<T>>> entries = new ArrayList<>();
        final List<Consumer<Editor<T>>> edits = new ArrayList<>();

        @Nullable UnaryOperator<String> widen;
        boolean tests;
        @Nullable Supplier<Layout<T>> layout;
        @Nullable UnaryOperator<T> current;
        @Nullable
        Function<Set<Namespaced>, BiFunction<Namespaced, Obj2ObjOrderedMap<String, T>, Obj2ObjOrderedMap<String, T>>> arranger;

        Internal<T> widen(UnaryOperator<String> widen) {
            this.widen = widen;
            return this;
        }

        Internal<T> tests() {
            this.tests = true;
            return this;
        }

        Internal<T> layout(Supplier<Layout<T>> layout) {
            this.layout = layout;
            return this;
        }

        Internal<T> current(UnaryOperator<T> current) {
            this.current = current;
            return this;
        }

        Internal<T> arrange(Function<Set<Namespaced>, BiFunction<Namespaced, Obj2ObjOrderedMap<String, T>, Obj2ObjOrderedMap<String, T>>> arranger) {
            this.arranger = arranger;
            return this;
        }

        Internal<T> entries(Consumer<Editor<T>> entries) {
            this.entries.add(entries);
            return this;
        }

        Internal<T> edits(Consumer<Editor<T>> edits) {
            this.edits.add(edits);
            return this;
        }

    }

}
