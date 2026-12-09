/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.primer;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;

/**
 * A Cleanroom mod's code that runs at boot.
 * <p>
 * A mod has at most one, and it needs a public no-argument constructor.
 * <p>
 * The primer's id corresponds to the mod's id, and {@code mod.json}'s {@code primer} member describes the primers.
 * <p>
 * Every primer is constructed before the first one starts. A class a primer loads misses every transformer and mixin
 * registered after it, so a primer touches no game class.
 */
public interface Primer {

    /**
     * Called once, in the primer's {@linkplain ModDescriptor.PrimerOrder.Stage stage}.
     *
     * @param context valid until this method exits
     */
    void start(StartContext context);

}
