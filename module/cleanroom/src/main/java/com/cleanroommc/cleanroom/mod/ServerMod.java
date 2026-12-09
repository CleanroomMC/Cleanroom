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

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * A Cleanroom mod's entrypoint on the physical dedicated server. It is never loaded on a client, which runs its
 * integrated server without it.
 * <p>
 * It is found, constructed and limited as {@link Mod} is, and its {@link #setup} runs after the mod's {@link Mod}.
 * <p>
 * <b>A source holds at most one concrete implementor</b>, and a second one stops the launch with a report that names both
 * classes. The class can't also implement {@link Mod} or {@link ClientMod}.
 */
@SideOnly(Side.SERVER)
public interface ServerMod {

    /**
     * @param mod valid only until this method returns
     */
    void setup(ModSetup mod);

}
