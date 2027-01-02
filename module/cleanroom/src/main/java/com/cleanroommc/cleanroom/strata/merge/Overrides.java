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

import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Each id's winning value, with the stratum it came from and the strata it displaced.
 *
 * @param byId in the order ids were first contributed
 */
public record Overrides<E>(Map<Namespaced, Merged<E>> byId) {

    private static final Overrides<?> EMPTY = new Overrides<>(Map.of());

    @SuppressWarnings("unchecked")
    public static <E> Overrides<E> empty() {
        return (Overrides<E>) EMPTY;
    }

    public @Nullable Merged<E> get(Namespaced id) {
        return byId.get(Identifier.of(id));
    }

    /**
     * @return a copy holding each id's value alone, in {@link #byId} order
     */
    public Obj2ObjOrderedMap<Namespaced, E> values() {
        Obj2ObjOrderedMap.Builder<Namespaced, E> out = Obj2ObjOrderedMap.builder(byId.size());
        byId.forEach((id, merged) -> out.put(id, merged.value()));
        return out.build();
    }

}
