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

/**
 * An item and its meta packed into one long, for primitive maps. The item is an ordinal the map's owner hands out, as
 * a registry snapshot can remap item ids.
 * <p>
 * It keeps all 32 bits of the meta, so a meta of 65536 or more never reads as another. An entry for every meta uses
 * {@code OreDictionary.WILDCARD_VALUE}. {@link CraftingIndex} packs its own keys, because they also hold a slot and
 * follow {@code RecipeItemHelper}, which matches on the meta's low 16 bits.
 */
public final class ItemMetaKey {

    private ItemMetaKey() { }

    public static long of(int ordinal, int meta) {
        return (long) ordinal << 32 | meta & 0xFFFFFFFFL;
    }

}
