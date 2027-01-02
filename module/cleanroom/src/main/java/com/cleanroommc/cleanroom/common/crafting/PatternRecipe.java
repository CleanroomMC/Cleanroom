/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.crafting;

import org.jspecify.annotations.Nullable;

import net.minecraft.item.crafting.IRecipe;

/**
 * A crafting recipe that describes the grids it matches, so a lookup only tries it on those grids. A recipe that
 * doesn't describe itself is tried on every lookup.
 * <p>
 * {@link #matches} still decides. The pattern only has to cover every grid {@code matches} accepts, so a recipe that
 * also checks NBT or the world describes the grids before those checks.
 * Use {@link KeyedIngredient} to tell the index which items a custom ingredient accepts.
 * <p>
 * The index trusts the pattern while the class that declares {@link #pattern()} also declares or inherits
 * {@code matches}. A subclass that overrides {@code matches} without {@code pattern()} is tried on every lookup.
 */
public interface PatternRecipe extends IRecipe {

    /**
     * Read when the index builds, which happens again after the registry or the ore dictionary changes.
     *
     * @return null to be tried on every lookup
     */
    @Nullable
    CraftingPattern pattern();

}
