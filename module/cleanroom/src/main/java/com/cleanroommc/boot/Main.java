/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.boot;

import com.cleanroommc.cleanroom.util.HideFromUserdev;

/**
 * A marker that mods look up by name to detect Cleanroom.
 * Used in Cleanroom Relauncher, CrashAssistant, StellarCore and more.
 * Read the {@code cleanroom.version} system property instead, Cleanroom sets it before any mod loads.
 *
 * @see com.cleanroommc.cleanroom.boot.Main for the actual launcher
 * @deprecated set to be removed in 1.0.0.
 */
@Deprecated(forRemoval = true)
@HideFromUserdev(replacement = "cleanroom.version system property")
public final class Main { }
