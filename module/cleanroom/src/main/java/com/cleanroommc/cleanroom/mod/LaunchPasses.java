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

import com.cleanroommc.cleanroom.mod.lifecycle.Pass;

import net.minecraftforge.fml.common.ModClassLoader;

import java.util.List;

/**
 * The passes the launch runs, in order. They stay out of {@link ModLoading}, which boot initializes before mixins
 * apply, so that {@link MinecraftServer} isn't loaded that early.
 */
public final class LaunchPasses {

    /**
     * Each mod's entrypoints are constructed and run their setup.
     */
    public static final Pass<ModClassLoader> SETUP = Pass.of("setup", ModClassLoader.class);
    /**
     * Messages sent between mods are delivered.
     */
    public static final Pass<Void> MESSAGES = Pass.of("messages", Void.class);
    /**
     * Mods change what every mod added.
     */
    public static final Pass<Void> LATE_AMEND = Pass.of("late_amend", Void.class);
    /**
     * The launch order. The server passes repeat for each server.
     */
    public static final List<Pass<?>> ORDER = List.of(SETUP, Milestone.MODS, Milestone.OBJECTS, MESSAGES, LATE_AMEND,
            Milestone.LOADED, Milestone.SERVER_OPENING, Milestone.WORLD_LOADED, Milestone.SERVER_READY,
            Milestone.SERVER_CLOSING, Milestone.SERVER_CLOSED);

    private LaunchPasses() { }

}
