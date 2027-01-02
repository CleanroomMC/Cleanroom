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

/**
 * A message another mod sent through {@code FMLInterModComms}, for {@link ModSetup#communicate}.
 *
 * @param sender the sending mod's id
 * @param key   the original Forge message key
 * @param value a {@code String}, {@code NBTTagCompound}, {@code ItemStack}, {@code ResourceLocation} or
 *              {@code Function}
 */
public record ModMessage(String sender, String key, Object value) { }
