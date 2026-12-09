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
 * Writes Minecraft's crash reports with {@link CrashText}.
 * The loader applies Forge's side checks to this package even though it excludes other byte transformers.
 */
@ExcludeFromTransformation @NullMarked package com.cleanroommc.cleanroom.crash;

import com.cleanroommc.cleanroom.boot.transform.ExcludeFromTransformation;

import org.jspecify.annotations.NullMarked;
