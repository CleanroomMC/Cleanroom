/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label.legacy;

import com.cleanroommc.cleanroom.label.Label;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labelable;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import net.minecraft.world.biome.Biome;
import net.minecraftforge.common.BiomeDictionary;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * {@code BiomeDictionary} over the shared biome labels. A type maps to its name in lowercase, and a type with subtypes
 * is a code label that references them, so {@code cleanroom:water} holds {@code #cleanroom:ocean} and
 * {@code #cleanroom:river}.
 * <p>
 * Writes during mod loading show in the mirrors at once, with their supertypes, and reach the index on its next bake.
 * Later writes throw.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.label.Labels")
public final class BiomeLabels {

    public static final String NAMESPACE = Labels.SHARED;

    private static final Object LOCK = new Object();
    private static final Obj2ObjMap<BiomeDictionary.Type, MirrorSet<Biome>> BIOMES = Obj2ObjMap.concurrentIdentity();
    private static final Obj2ObjMap<Biome, MirrorSet<BiomeDictionary.Type>> TYPES = Obj2ObjMap.concurrentIdentity();
    // Guarded by LOCK
    private static final Obj2ObjOrderedMap<BiomeDictionary.Type, LinkedHashSet<Biome>> CODE = Obj2ObjMap.linked();
    private static final Obj2ObjOrderedMap<BiomeDictionary.Type, Edit> EDITS = Obj2ObjMap.linked();
    private static final List<Write> LOG = new ArrayList<>();
    private static final Set<Biome> GUESSED = new HashSet<>();
    // Written while Type initializes, when another thread may hold LOCK and wait for Type
    private static final List<Supertype> SUPERTYPES = new CopyOnWriteArrayList<>();

    private static volatile LabelIndex<Biome> installed = Labels.BIOME.live();

    private BiomeLabels() { }

    public static Namespaced label(BiomeDictionary.Type type) {
        return new Identifier(NAMESPACE, type.getName().toLowerCase(Locale.ROOT));
    }

    /**
     * {@code Type}'s constructor, so the code label of a type with subtypes exists before any biome has it.
     */
    public static void created(BiomeDictionary.Type type, List<BiomeDictionary.Type> subTypes) {
        if (!subTypes.isEmpty()) {
            SUPERTYPES.add(new Supertype(type, List.copyOf(subTypes)));
        }
    }

    /**
     * {@code BiomeDictionary.addTypes} after its registry check. Logs at most one {@link Write} per call.
     *
     * @param supertypes every type that holds one of {@code types} as a subtype
     */
    public static void add(Biome biome, BiomeDictionary.Type[] types, Collection<BiomeDictionary.Type> supertypes) {
        OreLabels.requireLoading("BiomeDictionary.addTypes(" + biome.getRegistryName() + ")");
        synchronized (LOCK) {
            List<BiomeDictionary.Type> shown = new ArrayList<>(List.of(types));
            shown.addAll(supertypes);
            boolean changed = false;
            for (BiomeDictionary.Type type : shown) {
                Edit edit = EDITS.get(type);
                changed |= edit != null && edit.removed().remove(biome);
            }
            for (BiomeDictionary.Type type : types) {
                changed |= CODE.computeIfAbsent(type, _ -> new LinkedHashSet<>()).add(biome);
            }
            if (changed) {
                LOG.add(new Write(biome, List.copyOf(shown), false));
            }
            show(biome, shown);
        }
    }

    /**
     * Shows types in the mirrors, with their supertypes, for a biome created after mods loaded. A hook that writes
     * them on each bake makes them reach the index on its next bake.
     */
    public static void show(Biome biome, BiomeDictionary.Type... types) {
        synchronized (LOCK) {
            List<BiomeDictionary.Type> shown = new ArrayList<>(List.of(types));
            // A supertype may be another type's subtype, so each one shown is walked up in turn
            for (int i = 0; i < shown.size(); i++) {
                BiomeDictionary.Type sub = shown.get(i);
                for (Supertype supertype : SUPERTYPES) {
                    if (supertype.subTypes().contains(sub) && !shown.contains(supertype.type())) {
                        shown.add(supertype.type());
                    }
                }
            }
            show(biome, shown);
        }
    }

    private static void show(Biome biome, List<BiomeDictionary.Type> shown) {
        for (BiomeDictionary.Type type : shown) {
            MirrorSet<Biome> mirror = mirror(type);
            Set<Biome> grown = new LinkedHashSet<>(mirror.shown());
            if (grown.add(biome)) {
                mirror.show(grown);
            }
        }
        MirrorSet<BiomeDictionary.Type> mirror = mirror(biome);
        Set<BiomeDictionary.Type> grown = new LinkedHashSet<>(mirror.shown());
        if (grown.addAll(shown)) {
            mirror.show(grown);
        }
    }

    /**
     * Drops what {@link #show} added, back to the index and the writes of mod loading.
     */
    public static void reset() {
        install(installed);
    }

    /**
     * Takes types off a biome, for mods that remove them from {@code BiomeDictionary}'s private sets. The mirrors show it
     * at once and the index on its next bake. A supertype stays, unless it is among {@code types}, and
     * {@code BiomeDictionary.addTypes} brings a removed type back.
     */
    public static void remove(Biome biome, Collection<BiomeDictionary.Type> types) {
        synchronized (LOCK) {
            List<BiomeDictionary.Type> removed = List.copyOf(types);
            Set<BiomeDictionary.Type> kept = new LinkedHashSet<>(mirror(biome).shown());
            removed.forEach(kept::remove);
            for (BiomeDictionary.Type type : removed) {
                Edit edit = edit(type);
                edit.added().remove(biome);
                edit.removed().add(biome);
                Set<Biome> left = new LinkedHashSet<>(mirror(type).shown());
                left.remove(biome);
                mirror(type).show(left);
            }
            for (Supertype supertype : SUPERTYPES) {
                if (kept.contains(supertype.type())) {
                    // The bake may have given it the type only through a removed subtype
                    edit(supertype.type()).added().add(biome);
                }
            }
            LOG.add(new Write(biome, removed, true));
            mirror(biome).show(kept);
        }
    }

    /**
     * {@code BiomeDictionary.getBiomes}, unmodifiable as it was.
     */
    public static Set<Biome> biomes(BiomeDictionary.Type type) {
        return mirror(type);
    }

    private static Set<Biome> biomes(LabelIndex<Biome> index, BiomeDictionary.Type type, List<Write> pending) {
        Set<Biome> out = new LinkedHashSet<>(index.values(Labels.BIOME.label(label(type))));
        for (Write write : pending) {
            if (write.types().contains(type)) {
                if (write.removed()) {
                    out.remove(write.biome());
                } else {
                    out.add(write.biome());
                }
            }
        }
        out.removeIf(biome -> !ForgeRegistries.BIOMES.containsValue(biome));
        return out;
    }

    /**
     * Returns the biome's types without guessing types when none are assigned.
     */
    public static Set<BiomeDictionary.Type> types(Biome biome) {
        return mirror(biome);
    }

    private static Set<BiomeDictionary.Type> types(LabelIndex<Biome> index, Biome biome, List<Write> pending) {
        Set<BiomeDictionary.Type> out = new LinkedHashSet<>();
        for (Label<Biome> label : index.of(biome)) {
            if (label.namespace().equals(NAMESPACE)) {
                out.add(type(label));
            }
        }
        for (Write write : pending) {
            if (write.biome() == biome) {
                if (write.removed()) {
                    write.types().forEach(out::remove);
                } else {
                    out.addAll(write.types());
                }
            }
        }
        return out;
    }

    /**
     * Whether {@code ensureHasTypes} may guess {@code biome}'s types, at most once per biome per run and never for a
     * biome code or data already typed.
     */
    public static boolean guesses(Biome biome) {
        synchronized (LOCK) {
            return !OreLabels.settled()
                    && mirror(biome).isEmpty()
                    && CODE.valueStream().noneMatch(biomes -> biomes.contains(biome))
                    && GUESSED.add(biome);
        }
    }

    /**
     * Code registrations, and the code labels of types with subtypes, in the code band.
     */
    public static void code(Labelable.Editor<Biome> editor) {
        synchronized (LOCK) {
            long stamp = LOG.size();
            CODE.forEach((type, biomes) -> editor.label(label(type)).stamp(stamp).addAll(biomes));
            for (Supertype supertype : SUPERTYPES) {
                var entry = editor.label(label(supertype.type())).stamp(stamp);
                supertype.subTypes().forEach(sub -> entry.includeIfPresent(Labels.BIOME.label(label(sub))));
            }
        }
    }

    /**
     * What {@link #remove} took, above the entries of mods and below world packs.
     */
    public static void edits(Labelable.Editor<Biome> editor) {
        synchronized (LOCK) {
            long stamp = LOG.size();
            EDITS.forEach((type, edit) -> {
                if (edit.added().isEmpty() && edit.removed().isEmpty()) {
                    return;
                }
                editor.label(label(type)).stamp(stamp).addAll(edit.added()).removeAll(edit.removed());
            });
        }
    }

    /**
     * The biome labelable's {@code liveChanged}. A shared biome label from data creates its {@code Type}. Biomes that
     * left the registry, as Open Terrain Generator's do, leave the mirrors.
     */
    public static void install(LabelIndex<Biome> index) {
        install(() -> index);
    }

    /**
     * Reads the index under the lock, so a live change that read an older index first can't overwrite a newer one.
     */
    public static void install(Supplier<LabelIndex<Biome>> view) {
        synchronized (LOCK) {
            LabelIndex<Biome> index = view.get();
            installed = index;
            TYPES.removeIf((biome, mirror) -> {
                if (ForgeRegistries.BIOMES.containsValue(biome)) {
                    return false;
                }
                // A mod may still hold the set
                mirror.show(Set.of());
                return true;
            });
            for (Namespaced label : index.labels()) {
                if (label.namespace().equals(NAMESPACE)) {
                    type(label);
                }
            }
            List<Write> pending = pending(index);
            for (BiomeDictionary.Type type : BiomeDictionary.Type.getAll()) {
                mirror(type).show(biomes(index, type, pending));
            }
            for (Biome biome : ForgeRegistries.BIOMES.getValuesCollection()) {
                mirror(biome).show(types(index, biome, pending));
            }
        }
    }

    private static MirrorSet<Biome> mirror(BiomeDictionary.Type type) {
        return mirror(BIOMES, type, key -> biomes(installed, key, pending(installed)));
    }

    private static MirrorSet<BiomeDictionary.Type> mirror(Biome biome) {
        return mirror(TYPES, biome, key -> types(installed, key, pending(installed)));
    }

    private static <K, T> MirrorSet<T> mirror(Obj2ObjMap<K, MirrorSet<T>> mirrors, K key,
            Function<K, Set<T>> contents) {
        MirrorSet<T> mirror = mirrors.get(key);
        if (mirror != null) {
            return mirror;
        }
        synchronized (LOCK) {
            return mirrors.computeIfAbsent(key, _ -> {
                MirrorSet<T> created = new MirrorSet<>();
                created.show(contents.apply(key));
                return created;
            });
        }
    }

    private static BiomeDictionary.Type type(Namespaced label) {
        return BiomeDictionary.Type.getType(label.path().toUpperCase(Locale.ROOT));
    }

    private static List<Write> pending(LabelIndex<Biome> index) {
        if (index.stamp() == Long.MAX_VALUE) {
            return List.of();
        }
        int from = (int) Math.max(0, index.stamp());
        return from >= LOG.size() ? List.of() : List.copyOf(LOG.subList(from, LOG.size()));
    }

    private static Edit edit(BiomeDictionary.Type type) {
        return EDITS.computeIfAbsent(type, _ -> new Edit(new LinkedHashSet<>(), new LinkedHashSet<>()));
    }

    /**
     * Unmodifiable live-view set swapped atomically so callers holding a reference see updates without tearing.
     */
    private static final class MirrorSet<T> extends AbstractSet<T> {

        private volatile Set<T> shown = Set.of();

        @Override
        public Iterator<T> iterator() {
            return shown.iterator();
        }

        @Override
        public int size() {
            return shown.size();
        }

        @Override
        public boolean contains(Object o) {
            return shown.contains(o);
        }

        Set<T> shown() {
            return shown;
        }

        void show(Set<T> next) {
            if (!next.equals(shown)) {
                shown = Collections.unmodifiableSet(new LinkedHashSet<>(next));
            }
        }

    }

    /**
     * @param types the type added and its supertypes, which the mirrors show until the next bake expands references, or
     *              the types removed
     */
    private record Write(Biome biome, List<BiomeDictionary.Type> types, boolean removed) { }

    private record Edit(Set<Biome> added, Set<Biome> removed) { }

    private record Supertype(BiomeDictionary.Type type, List<BiomeDictionary.Type> subTypes) { }

}
