/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

/**
 * How a Cleanroom mod declares itself. {@code mod.json} at the source's root holds its metadata, and classes that implement
 * {@link com.cleanroommc.cleanroom.mod.Mod}, {@link com.cleanroommc.cleanroom.mod.ClientMod} or
 * {@link com.cleanroommc.cleanroom.mod.ServerMod} are its entrypoints.
 * The loader applies Forge's side checks to this package even though it excludes other byte transformers.
 */
@ExcludeFromTransformation @NullMarked package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.boot.transform.ExcludeFromTransformation;

import org.jspecify.annotations.NullMarked;
