/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.util.HideFromUserdev;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;

/**
 * A Forge mod, a built-in mod or a container a coremod injects, with its Forge types for the Forge APIs that take them.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.mod.ModHandle")
public final class LegacyModHandle extends ModHandle {

    LegacyModHandle(ModContainer container) {
        super(container);
    }

    /**
     * For a container Forge keeps outside the mod list, such as OptiFine's.
     */
    public static LegacyModHandle of(ModContainer container) {
        if (container instanceof CleanroomModContainer) {
            throw new IllegalArgumentException(container + " is a Cleanroom mod, so it has no legacy handle");
        }
        return (LegacyModHandle) Mods.handle(container);
    }

    public ModContainer asModContainer() {
        return container;
    }

    public ModMetadata asModMetadata() {
        return container.getMetadata();
    }

}
