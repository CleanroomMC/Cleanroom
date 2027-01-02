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
 * The scheduler every mod loads on. {@link com.cleanroommc.cleanroom.mod.lifecycle.ModLifecycle} runs passes in launch
 * order, and each mod's units for a pass at its place in load order. Nothing here links a class of Forge's or
 * Minecraft's.
 */
@ExcludeFromTransformation @NullMarked package com.cleanroommc.cleanroom.mod.lifecycle;

import com.cleanroommc.cleanroom.boot.transform.ExcludeFromTransformation;

import org.jspecify.annotations.NullMarked;
