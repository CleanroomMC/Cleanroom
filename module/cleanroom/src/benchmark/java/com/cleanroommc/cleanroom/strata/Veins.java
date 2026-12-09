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

import com.cleanroommc.cleanroom.strata.merge.Deposit;

import java.util.List;

/**
 * Reaches the package-private parts of Strata for benchmarks in other packages.
 */
public final class Veins {

    private Veins() { }

    /**
     * What merges {@code deposits}, before the finish step.
     */
    @SuppressWarnings("unchecked")
    public static <E, P> P prepare(Vein<E, ?> vein, List<Deposit<E>> deposits) {
        return (P) vein.prepare(deposits);
    }

    public static <E, R> R bake(Vein<E, R> vein, List<Deposit<E>> deposits) {
        return vein.finish(vein.prepare(deposits));
    }

}
