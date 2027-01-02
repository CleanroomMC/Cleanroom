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

import java.util.List;

/**
 * One id's values after {@link StrataMerge#accumulating}, with the exclusions no higher layer lifted. A bake that
 * expands values further, such as references, subtracts {@code excluded} again afterwards.
 */
public record Accumulated<V>(List<V> values, List<V> excluded) {

    public Accumulated {
        values = List.copyOf(values);
        excluded = List.copyOf(excluded);
    }

}
