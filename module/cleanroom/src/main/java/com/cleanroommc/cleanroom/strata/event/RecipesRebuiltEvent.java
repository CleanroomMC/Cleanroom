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

import net.minecraftforge.fml.relauncher.Side;

/**
 * Posted on the side's game thread after Strata replaced the recipe registry's contents, which reassigns recipe ids.
 * Anything that caches recipes or their ids, such as a recipe viewer, should rebuild from the registry.
 *
 * @param side the logical side whose view of the registry changed
 */
public record RecipesRebuiltEvent(Side side) implements Event { }
