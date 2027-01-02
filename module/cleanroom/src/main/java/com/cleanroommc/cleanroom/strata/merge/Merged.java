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

import com.cleanroommc.cleanroom.strata.source.Stratum;

import java.util.List;

/**
 * One id's surviving value, with the stratum that won and the strata it displaced, lowest first.
 */
public record Merged<V>(V value, Stratum source, List<Stratum> overridden) {

    public Merged {
        overridden = List.copyOf(overridden);
    }

}
