/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.function.Predicate;

/**
 * Implemented by a {@link PatchModule} that registers more than one transformer or checks per-mod toggles.
 */
@Boot
public interface PatchInstaller {

    /**
     * @param enabled answers whether the named field on {@code CompatibilityConfig.Mods} is true
     */
    void install(GameLoader loader, Predicate<String> enabled);

}
