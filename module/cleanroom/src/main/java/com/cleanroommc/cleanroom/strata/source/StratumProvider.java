/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import java.util.List;
import java.util.function.Supplier;

/**
 * Builds a basin's layers again for every reload.
 */
@FunctionalInterface
public interface StratumProvider {

    /**
     * Reads game state on the game thread.
     *
     * @return opens the sources on a worker, lowest layer first. It closes what it opened when it throws
     */
    Supplier<List<Stratum>> capture();

}
