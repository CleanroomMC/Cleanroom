/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.merge;

import com.cleanroommc.cleanroom.strata.Reported;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjCursor;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;
import org.slf4j.event.Level;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The layering strategies and their attribution logging.
 */
public final class StrataMerge {

    private StrataMerge() { }

    public static <E> Overrides<E> overriding(String category, List<Deposit<E>> entries) {
        Attribution attribution = new Attribution(category);
        Obj2ObjOrderedMap<Namespaced, Deposit<E>> winners = Obj2ObjMap.linked();
        Obj2ObjMap<Namespaced, List<Stratum>> displaced = null;
        for (Deposit<E> entry : entries) {
            Namespaced id = entry.id();
            if (entry.removes()) {
                Deposit<E> removed = winners.remove(id);
                if (removed == null) {
                    noOpRemoval(category, entry);
                } else {
                    attribution.count(id, entry.source(), removed.source(), true);
                }
                if (displaced != null) {
                    displaced.remove(id);
                }
                continue;
            }
            Deposit<E> previous = winners.put(id, entry);
            if (previous != null) {
                attribution.count(id, entry.source(), previous.source(), false);
                if (displaced == null) {
                    displaced = Obj2ObjMap.create();
                }
                displaced.computeIfAbsent(id, _ -> new ArrayList<>(2)).add(previous.source());
            }
        }
        attribution.flush();
        Obj2ObjOrderedMap<Namespaced, Merged<E>> out = Obj2ObjMap.linked(winners.size());
        Obj2ObjMap<Namespaced, List<Stratum>> history = displaced;
        winners.forEach((id, winner) -> {
            List<Stratum> overridden = history == null ? null : history.get(id);
            out.put(id, new Merged<>(winner.value(), winner.source(),
                            overridden == null ? List.of() : List.copyOf(overridden)));
        });
        return new Overrides<>(Collections.unmodifiableMap(out.asMap()));
    }

    public static <E, R> Overrides<R> overriding(String category, Map<Namespaced, List<Deposit<E>>> candidates,
            Function<Deposit<E>, R> bake, List<String> problems) {
        Attribution attribution = new Attribution(category);
        Obj2ObjOrderedMap<Namespaced, Merged<R>> out = Obj2ObjMap.linked();
        candidates.forEach((id, entries) -> {
            for (int i = entries.size() - 1; i >= 0; i--) {
                Deposit<E> entry = entries.get(i);
                R baked;
                try {
                    baked = bake.apply(entry);
                } catch (RuntimeException e) {
                    Reported.skip(category, id, entry.source(), e, problems);
                    continue;
                }
                List<Stratum> displaced = i == 0 ? List.of() : new ArrayList<>(i);
                for (int j = 0; j < i; j++) {
                    displaced.add(entries.get(j).source());
                    attribution.count(id, entries.get(j + 1).source(), entries.get(j).source(), false);
                }
                out.put(id, new Merged<>(baked, entry.source(),
                                displaced.isEmpty() ? List.of() : List.copyOf(displaced)));
                break;
            }
        });
        attribution.flush();
        return new Overrides<>(Collections.unmodifiableMap(out.asMap()));
    }

    public static <E> Map<Namespaced, List<Deposit<E>>> candidates(String category, List<Deposit<E>> entries) {
        Attribution attribution = new Attribution(category);
        Obj2ObjOrderedMap<Namespaced, List<Deposit<E>>> out = Obj2ObjMap.linked();
        for (Deposit<E> entry : entries) {
            if (!entry.removes()) {
                out.computeIfAbsent(entry.id(), _ -> new ArrayList<>()).add(entry);
                continue;
            }
            List<Deposit<E>> removed = out.remove(entry.id());
            if (removed == null) {
                noOpRemoval(category, entry);
            } else {
                attribution.count(entry.id(), entry.source(), removed.getLast().source(), true);
            }
        }
        attribution.flush();
        for (Obj2ObjCursor<Namespaced, List<Deposit<E>>> cursor = out.cursor(); cursor.hasNext();) {
            cursor.next();
            cursor.value(List.copyOf(cursor.value()));
        }
        return Collections.unmodifiableMap(out.asMap());
    }

    public static <E, V> Overrides<Accumulated<V>> accumulating(String category, List<Deposit<E>> entries,
            Function<E, List<V>> values) {
        return accumulating(category, entries, values, value -> {
            if (value instanceof LayeredValue<?> layered && !layered.exclude().isEmpty()) {
                throw new IllegalArgumentException("Strata category '" + category + "' needs an exclusion extractor");
            }
            return List.of();
        });
    }

    public static <E, V> Overrides<Accumulated<V>> accumulating(String category, List<Deposit<E>> entries,
            Function<E, List<V>> values, Function<E, List<V>> exclude) {
        Obj2ObjOrderedMap<Namespaced, Merged<Accumulated<V>>> out = Obj2ObjMap.linked();
        layered(category, entries).forEach((id, layers) -> {
            ObjOrderedSet<V> gathered = ObjSet.linked();
            ObjOrderedSet<V> excluded = null;
            for (Deposit<E> layer : layers.value()) {
                List<V> added = values.apply(layer.value());
                gathered.asSet().addAll(added);
                if (excluded != null && !added.isEmpty()) {
                    added.forEach(excluded::remove);
                }
                List<V> taken = exclude.apply(layer.value());
                if (!taken.isEmpty()) {
                    taken.forEach(gathered::remove);
                    if (excluded == null) {
                        excluded = ObjSet.linked();
                    }
                    excluded.asSet().addAll(taken);
                }
            }
            out.put(id, new Merged<>(new Accumulated<>(List.copyOf(gathered.asSet()),
                                    excluded == null ? List.of() : List.copyOf(excluded.asSet())),
                            layers.source(), layers.overridden()));
        });
        return new Overrides<>(Collections.unmodifiableMap(out.asMap()));
    }

    public static <E> Map<Namespaced, Merged<List<Deposit<E>>>> layered(String category, List<Deposit<E>> entries) {
        Attribution attribution = new Attribution(category);
        Obj2ObjOrderedMap<Namespaced, List<Deposit<E>>> kept = Obj2ObjMap.linked();
        Obj2ObjMap<Namespaced, ObjOrderedSet<Stratum>> displaced = null;
        for (Deposit<E> entry : entries) {
            Namespaced id = entry.id();
            if (entry.removes()) {
                List<Deposit<E>> removed = kept.remove(id);
                if (removed == null) {
                    noOpRemoval(category, entry);
                } else {
                    for (Stratum loser : sources(removed)) {
                        attribution.count(id, entry.source(), loser, true);
                    }
                }
                if (displaced != null) {
                    displaced.remove(id);
                }
                continue;
            }
            List<Deposit<E>> layers = kept.computeIfAbsent(id, _ -> new ArrayList<>(2));
            if (entry.value() instanceof LayeredValue<?> layered && layered.replace()) {
                ObjOrderedSet<Stratum> replaced = sources(layers);
                replaced.remove(entry.source());
                for (Stratum loser : replaced) {
                    attribution.count(id, entry.source(), loser, false);
                }
                if (!replaced.isEmpty()) {
                    if (displaced == null) {
                        displaced = Obj2ObjMap.create();
                    }
                    displaced.computeIfAbsent(id, _ -> ObjSet.linked()).addAll(replaced);
                }
                layers.clear();
            }
            layers.add(entry);
        }
        attribution.flush();
        Obj2ObjOrderedMap<Namespaced, Merged<List<Deposit<E>>>> out = Obj2ObjMap.linked(kept.size());
        Obj2ObjMap<Namespaced, ObjOrderedSet<Stratum>> history = displaced;
        kept.forEach((id, layers) -> {
            ObjOrderedSet<Stratum> overridden = history == null ? null : history.get(id);
            out.put(id, new Merged<>(List.copyOf(layers), layers.getLast().source(),
                            overridden == null ? List.of() : List.copyOf(overridden.asSet())));
        });
        return Collections.unmodifiableMap(out.asMap());
    }

    private static ObjOrderedSet<Stratum> sources(List<? extends Deposit<?>> layers) {
        ObjOrderedSet<Stratum> out = ObjSet.linked();
        for (Deposit<?> layer : layers) {
            out.add(layer.source());
        }
        return out;
    }

    private static void noOpRemoval(String category, Deposit<?> entry) {
        CleanroomLog.strata()
                .debug("[{}] '{}' removes '{}', which no lower layer defines", category, entry.source().name(),
                        entry.id());
    }

    private static final class Attribution {

        private final String category;
        private final Obj2IntMap<Pair> counts = Obj2IntMap.create();

        Attribution(String category) {
            this.category = category;
        }

        void count(Namespaced id, Stratum winner, @Nullable Stratum loser, boolean removal) {
            if (loser == null || winner.equals(loser)) {
                return;
            }
            CleanroomLog.strata()
                    .debug("[{}] '{}' {} '{}' from '{}'", category, winner.name(), removal ? "removes" : "overrides",
                            id, loser.name());
            counts.addAndGet(new Pair(winner, loser, removal), 1);
        }

        void flush() {
            counts.forEach((pair, count) -> CleanroomLog.strata()
                    .atLevel(Stratum.deliberate(pair.winner(), pair.loser()) ? Level.INFO : Level.WARN)
                    .log("[{}] '{}' {} {} entr{} from '{}'", category, pair.winner().name(),
                            pair.removal() ? "removes" : "overrides", count, count == 1 ? "y" : "ies",
                            pair.loser().name()));
        }

        private record Pair(Stratum winner, Stratum loser, boolean removal) { }

    }

}
