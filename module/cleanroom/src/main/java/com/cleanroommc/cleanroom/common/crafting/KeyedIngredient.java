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

import com.cleanroommc.cleanroom.label.Labels;

import net.minecraft.item.Item;
import net.minecraft.item.crafting.Ingredient;

/**
 * An ingredient that names the items it accepts, so {@link CraftingIndex} can file recipes by them. {@link Ingredient}
 * implements it over its stacks.
 * <p>
 * The index trusts {@link #keys} while the class that declares it also declares or inherits {@code apply} and
 * {@code getValidItemStacksPacked}. A subclass that overrides either without {@code keys} counts as accepting any
 * non-empty stack.
 */
public interface KeyedIngredient {

    /**
     * Reports every item and metadata {@code apply} can accept. An extra key only adds a candidate to some lookups. A
     * missing key can keep a matching recipe from being found.
     *
     * @return false when the ingredient can't name them, which counts as accepting any non-empty stack
     */
    boolean keys(Keys keys);

    @FunctionalInterface
    interface Keys {

        /**
         * @param meta as {@code ItemStack.getMetadata()} reads it, or {@link Labels#WILDCARD} for any
         */
        void accept(Item item, int meta);

    }

}
