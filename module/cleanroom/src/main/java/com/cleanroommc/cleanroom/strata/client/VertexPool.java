/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.vectra.api.function.HashStrategy;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import java.util.Arrays;

/**
 * Hands equal vertex arrays out as one, to many threads at once.
 */
public final class VertexPool {

    // Arrays.hashCode folds many different quads onto one value
    private static final HashStrategy<int[]> CONTENT = new HashStrategy<>() {

        @Override
        public int hashCode(int[] data) {
            long hash = data.length;
            for (int value : data) {
                hash = (hash ^ value) * 0x9E3779B97F4A7C15L;
            }
            return (int) (hash >>> 32);
        }

        @Override
        public boolean equals(int[] a, int[] b) {
            return Arrays.equals(a, b);
        }

    };

    @SuppressWarnings("unchecked") private final Obj2ObjMap<int[], int[]>[] stripes = new Obj2ObjMap[64];

    public VertexPool() {
        Arrays.setAll(stripes, _ -> Obj2ObjMap.custom(CONTENT));
    }

    /**
     * The first array equal to {@code data} that this pool was handed.
     */
    public int[] canonical(int[] data) {
        Obj2ObjMap<int[], int[]> stripe = stripes[CONTENT.hashCode(data) >>> 26];
        synchronized (stripe) {
            int[] first = stripe.putIfAbsent(data, data);
            return first == null ? data : first;
        }
    }

}
