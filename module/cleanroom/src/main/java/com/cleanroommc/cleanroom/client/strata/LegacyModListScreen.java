/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.strata;

import net.minecraft.client.gui.GuiScreen;

/**
 * Marks a mod list that opens the Strata screen instead. Checking for this interface never loads the list's own class,
 * which other mods may still be mixing into.
 */
public interface LegacyModListScreen {

    GuiScreen getParent();

}
