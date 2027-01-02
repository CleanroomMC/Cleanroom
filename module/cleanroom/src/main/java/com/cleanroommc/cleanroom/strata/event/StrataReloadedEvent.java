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
import com.cleanroommc.cleanroom.strata.StrataPipeline;

import net.minecraftforge.fml.relauncher.Side;

/**
 * Posted on a side's game thread after a reload of every category that side owns, such as {@code /reload},
 * {@code /strata reload}, a full resource reload, or the load at startup. It follows the {@link VeinReloadedEvent} of
 * each category. Reloading some categories and client syncs post only those.
 */
public record StrataReloadedEvent(Side side, StrataPipeline.Generation generation) implements Event { }
