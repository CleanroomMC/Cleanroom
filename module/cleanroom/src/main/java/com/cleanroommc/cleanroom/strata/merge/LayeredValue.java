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
 * An entry that may discard or take out what lower layers accumulated for its id.
 * {@link StrataMerge#accumulating} and {@link StrataMerge#layered} read it.
 * {@snippet lang = json:
 * { "replace": true, "values": ["a", "b"], "exclude": ["c"] }
 * }
 */
public interface LayeredValue<V> {

    boolean replace();

    /**
     * Values to take out when the category uses this method as its exclusion extractor. A higher layer may add them
     * again.
     */
    default List<V> exclude() {
        return List.of();
    }

}
