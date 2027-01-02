/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.event;

import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.strata.Vein;

import net.minecraftforge.fml.relauncher.Side;

/**
 * Posted on the receiving side's game thread for each category that a reload or a client sync applied, whether or
 * not its result changed. The whole batch has applied by then, so a listener can read several categories together.
 * Categories follow the ones they depend on.
 *
 * @param side {@link Side#CLIENT} for a client sync, even though the category belongs to the server
 */
public record VeinReloadedEvent(Side side, Vein<?, ?> vein) implements Event { }
