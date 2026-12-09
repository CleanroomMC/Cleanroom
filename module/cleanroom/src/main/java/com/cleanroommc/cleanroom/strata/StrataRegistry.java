/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.cleanroom.strata.condition.Conditions;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Everything registered with Strata. Mods register through
 * {@link com.cleanroommc.cleanroom.strata.event.StrataSetupEvent}, and the registry freezes once that returns.
 */
public final class StrataRegistry {

    private static final Pattern CATEGORY_SEGMENT = Pattern.compile("[a-z0-9_.-]+");

    private final Obj2ObjOrderedMap<String, Basin> basins = Obj2ObjMap.linked();
    private final Obj2ObjOrderedMap<String, Registered> veins = Obj2ObjMap.linked();
    private final Obj2ObjMap<Vein<?, ?>, List<Contribution<?>>> contributions = Obj2ObjMap.identity();
    private final Conditions conditions = new Conditions();

    private volatile boolean open;
    private volatile boolean frozen;
    private volatile List<List<Vein<?, ?>>> waves = List.of();
    private volatile Map<String, Vein<?, ?>> synced = Map.of();
    private volatile Obj2ObjMap<Vein<?, ?>, List<Vein<?, ?>>> dependencies = Obj2ObjMap.of();
    private volatile Obj2ObjMap<Vein<?, ?>, List<Vein<?, ?>>> dependents = Obj2ObjMap.of();
    private volatile Obj2ObjMap<Vein<?, ?>, List<Contribution<?>>> dispatch = Obj2ObjMap.of();

    public StrataRegistry() {
        putBasin(Basin.DATA);
        putBasin(Basin.ASSETS);
    }

    static void validateCategory(String category) {
        for (String segment : category.split("/", -1)) {
            if (!segment(segment)) {
                throw new IllegalArgumentException("Invalid Strata category path '" + category + "'");
            }
        }
    }

    static boolean segment(String segment) {
        return CATEGORY_SEGMENT.matcher(segment).matches()
                && !segment.equals(".")
                && !segment.equals("..")
                && !Cache.reserved(segment);
    }

    /**
     * Adds {@code vein} and all it depends on.
     */
    static void upstream(Vein<?, ?> vein, Function<Vein<?, ?>, Collection<Vein<?, ?>>> edges, ObjSet<Vein<?, ?>> into) {
        if (into.add(vein)) {
            edges.apply(vein).forEach(dependency -> upstream(dependency, edges, into));
        }
    }

    private static List<List<Vein<?, ?>>> waves(List<Vein<?, ?>> all, Obj2ObjMap<Vein<?, ?>, Set<Vein<?, ?>>> edges) {
        Obj2IntMap<Vein<?, ?>> depths = Obj2IntMap.identity();
        List<List<Vein<?, ?>>> waves = new ArrayList<>();
        for (Vein<?, ?> vein : all) {
            int depth = depth(vein, edges, depths, new ArrayList<>());
            while (waves.size() <= depth) {
                waves.add(new ArrayList<>());
            }
            waves.get(depth).add(vein);
        }
        return waves;
    }

    private static int depth(Vein<?, ?> vein, Obj2ObjMap<Vein<?, ?>, Set<Vein<?, ?>>> edges,
            Obj2IntMap<Vein<?, ?>> depths, List<Vein<?, ?>> path) {
        int known = depths.getOrDefault(vein, -1);
        if (known >= 0) {
            return known;
        }
        int start = path.indexOf(vein);
        if (start >= 0) {
            List<String> cycle = new ArrayList<>();
            path.subList(start, path.size()).forEach(member -> cycle.add(member.key()));
            cycle.add(vein.key());
            throw new IllegalStateException("Strata categories depend on each other in a cycle: " + String.join(" -> ",
                                    cycle));
        }
        path.add(vein);
        int depth = 0;
        for (Vein<?, ?> dependency : edges.get(vein)) {
            depth = Math.max(depth, depth(dependency, edges, depths, path) + 1);
        }
        path.removeLast();
        depths.put(vein, depth);
        return depth;
    }

    private static Obj2ObjMap<Vein<?, ?>, List<Vein<?, ?>>> frozen(Obj2ObjMap<Vein<?, ?>, ? extends Collection<Vein<?, ?>>> edges) {
        Obj2ObjMap<Vein<?, ?>, List<Vein<?, ?>>> out = Obj2ObjMap.identity(edges.size());
        edges.forEach((vein, related) -> out.put(vein, List.copyOf(related)));
        return out;
    }

    public Conditions conditions() {
        return conditions;
    }

    public boolean frozen() {
        return frozen;
    }

    public synchronized List<Basin> basins() {
        return basins.valueStream().toList();
    }

    public synchronized List<Vein<?, ?>> veins() {
        return veins.valueStream().<Vein<?, ?>>map(Registered::vein).toList();
    }

    public synchronized @Nullable Vein<?, ?> get(String key) {
        Registered registered = veins.get(key);
        return registered == null ? null : registered.vein();
    }

    public Map<String, Vein<?, ?>> synced() {
        return synced;
    }

    public List<Vein<?, ?>> dependencies(Vein<?, ?> vein) {
        return dependencies.getOrDefault(vein, List.of());
    }

    public List<Vein<?, ?>> dependents(Vein<?, ?> vein) {
        return dependents.getOrDefault(vein, List.of());
    }

    public synchronized StrataRegistry open() {
        if (frozen) {
            throw new IllegalStateException("Strata setup has already run");
        }
        open = true;
        return this;
    }

    public synchronized void registerBasin(Basin basin) {
        checkOpen();
        putBasin(basin);
    }

    public synchronized void register(String modId, Vein<?, ?>... veins) {
        checkOpen();
        for (Vein<?, ?> vein : veins) {
            String key = vein.key();
            Registered existing = this.veins.putIfAbsent(key, new Registered(vein, modId));
            if (existing != null) {
                throw new IllegalStateException("Strata category '" + key + "' is registered by both '"
                                + existing.modId() + "' and '" + modId + "'");
            }
        }
    }

    public <E> void contribute(String modId, Vein<E, ?> category, Consumer<Vein.Entries<E>> action) {
        add(new Contribution<>(modId, false, action), category);
    }

    public <E> void edit(String modId, Vein<E, ?> category, Consumer<Vein.Entries<E>> action) {
        add(new Contribution<>(modId, true, action), category);
    }

    public synchronized void freeze() {
        if (frozen) {
            return;
        }
        open = false;
        contributions.forEach((category, added) -> {
            Registered registered = veins.get(category.key());
            if (registered == null) {
                List<String> mods = added.stream().map(Contribution::modId).distinct().toList();
                CleanroomLog.strata()
                        .warn("Ignoring contribution(s) from {} to unregistered Strata category '{}'", String.join(", ",
                                        mods),
                                category.key());
            } else if (registered.vein() != category) {
                throw new IllegalStateException("'" + added.getFirst().modId() + "' contributes to Strata category '"
                                + category.key() + "' through an instance that isn't the one '" + registered.modId()
                                + "' registered");
            }
        });
        List<Vein<?, ?>> all = veins();
        ObjSet<Vein<?, ?>> registered = ObjSet.identity();
        all.forEach(registered::add);
        Obj2ObjMap<Vein<?, ?>, Set<Vein<?, ?>>> edges = Obj2ObjMap.identity();
        Obj2ObjMap<Vein<?, ?>, List<Vein<?, ?>>> beforeEdges = Obj2ObjMap.identity();
        for (Vein<?, ?> vein : all) {
            if (basins.get(vein.basin().id()) != vein.basin()) {
                throw new IllegalStateException("Strata category '" + vein.key() + "' targets basin '"
                                + vein.basin().id() + "', which is not registered");
            }
            for (Vein<?, ?> other : all) {
                if (other.basin() == vein.basin() && other.category().startsWith(vein.category() + '/')) {
                    throw new IllegalStateException("Strata categories '" + vein.key() + "' and '" + other.key()
                                    + "' overlap, because one is a path prefix of the other");
                }
            }
            List<Vein<?, ?>> after = new ArrayList<>(vein.spec.after);
            vein.spec.afterKeys.stream().map(this::get).filter(Objects::nonNull).forEach(after::add);
            List<Vein<?, ?>> before = new ArrayList<>(vein.spec.before);
            vein.spec.beforeKeys.stream().map(this::get).filter(Objects::nonNull).forEach(before::add);
            List<Vein<?, ?>> related = new ArrayList<>(after);
            related.addAll(before);
            for (Vein<?, ?> other : related) {
                if (!registered.contains(other)) {
                    throw new IllegalStateException("Strata category '" + vein.key() + "' is ordered against '"
                                    + other.key() + "', which is not registered");
                }
                if (other.basin().side() != vein.basin().side()) {
                    throw new IllegalStateException("Strata category '" + vein.key() + "' is ordered against '"
                                    + other.key() + "', which lives on the other side");
                }
            }
            ObjOrderedSet<Vein<?, ?>> deps = ObjOrderedSet.identity();
            deps.asSet().addAll(after);
            edges.put(vein, deps.asSet());
            beforeEdges.put(vein, before);
        }
        for (Vein<?, ?> read : conditions.reads()) {
            if (!registered.contains(read)) {
                throw new IllegalStateException("A condition reads Strata category '" + read.key()
                                + "', which is not registered");
            }
            if (read.finishes()) {
                throw new IllegalStateException("A condition reads Strata category '" + read.key()
                                + "', which finishes on the game thread");
            }
        }
        all.forEach(vein -> beforeEdges.get(vein).forEach(dependent -> edges.get(dependent).add(vein)));
        ObjSet<Vein<?, ?>> upstream = ObjSet.identity();
        conditions.reads().forEach(read -> upstream(read, edges::get, upstream));
        for (Vein<?, ?> vein : all) {
            if (!upstream.contains(vein) && vein.decoders().stream().anyMatch(Decoder::conditional)) {
                for (Vein<?, ?> read : conditions.reads()) {
                    if (read.basin().side() == vein.basin().side()) {
                        edges.get(vein).add(read);
                    }
                }
            }
        }
        List<List<Vein<?, ?>>> ordered = waves(all, edges);
        Obj2ObjMap<Vein<?, ?>, List<Vein<?, ?>>> reverse = Obj2ObjMap.identity();
        Obj2ObjOrderedMap<String, Vein<?, ?>> withSchema = Obj2ObjMap.linked();
        for (List<Vein<?, ?>> wave : ordered) {
            for (Vein<?, ?> vein : wave) {
                reverse.put(vein, new ArrayList<>());
                edges.get(vein).forEach(dependency -> reverse.get(dependency).add(vein));
            }
            wave.stream()
                    .filter(vein -> vein.schema() != null)
                    .sorted(Comparator.comparing(Vein::key))
                    .forEach(vein -> withSchema.put(vein.key(), vein));
        }
        synced = Collections.unmodifiableMap(withSchema.asMap());
        dependencies = frozen(edges);
        dependents = frozen(reverse);
        Obj2ObjMap<Vein<?, ?>, List<Contribution<?>>> calls = Obj2ObjMap.identity();
        for (Registered each : veins.asMap().values()) {
            calls.put(each.vein(), dispatch(each.vein(), each.modId()));
        }
        dispatch = calls;
        waves = ordered;
        conditions.freeze();
        frozen = true;
    }

    @SuppressWarnings("unchecked")
    <E> List<Contribution<E>> contributions(Vein<E, ?> category) {
        return (List<Contribution<E>>) (List<?>) dispatch.getOrDefault(category, List.of());
    }

    List<List<Vein<?, ?>>> waves() {
        return waves;
    }

    private synchronized void add(Contribution<?> contribution, Vein<?, ?> category) {
        checkOpen();
        contributions.computeIfAbsent(category, _ -> new ArrayList<>()).add(contribution);
    }

    private <E> List<Contribution<?>> dispatch(Vein<E, ?> category, String owner) {
        List<Contribution<?>> out = new ArrayList<>();
        category.spec.entries.forEach(hook -> out.add(new Contribution<>(owner, false, hook)));
        category.spec.edits.forEach(hook -> out.add(new Contribution<>(owner, true, hook)));
        out.addAll(contributions.getOrDefault(category, List.of()));
        return List.copyOf(out);
    }

    private void checkOpen() {
        if (!open) {
            throw new IllegalStateException("Strata registrations are only accepted during StrataSetupEvent");
        }
    }

    private void putBasin(Basin basin) {
        for (Basin other : basins.asMap().values()) {
            if (other.id().equals(basin.id())) {
                throw new IllegalArgumentException("Strata basin '" + basin.id() + "' is already registered");
            }
            if (other.side() == basin.side() && other.directory().equals(basin.directory())) {
                throw new IllegalArgumentException("Strata basin '" + basin.id() + "' claims directory '"
                                + basin.directory() + "', which basin '" + other.id() + "' already claims");
            }
        }
        basins.put(basin.id(), basin);
    }

    private record Registered(Vein<?, ?> vein, String modId) { }

    record Contribution<E>(String modId, boolean edits, Consumer<Vein.Entries<E>> action) { }

}
