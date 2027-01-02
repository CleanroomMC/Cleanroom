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

import net.minecraft.item.crafting.Ingredient;

import java.util.List;

/**
 * The grids a recipe can match. {@link CraftingIndex} files a recipe by its pattern, see {@link PatternRecipe}.
 */
public sealed interface CraftingPattern {

    /**
     * Ingredients laid out in a grid, matched the way {@code ShapedRecipes} matches them. The pattern sits anywhere in
     * a grid it fits, every slot outside it is empty, and an {@link Ingredient#EMPTY} cell matches an empty slot.
     *
     * @param cells    row by row, {@code width * height} of them
     * @param mirrored whether the pattern also matches flipped left to right
     */
    record Shaped(int width, int height, List<Ingredient> cells, boolean mirrored) implements CraftingPattern { }

    /**
     * Ingredients in any order. A grid matches when its non-empty stacks pair up one to one with the inputs.
     */
    record Shapeless(List<Ingredient> inputs) implements CraftingPattern { }

}
