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

import com.cleanroommc.vectra.api.map.longs.Long2FloatMap;
import com.cleanroommc.vectra.api.map.longs.Long2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

import java.util.Map;

/**
 * {@code FurnaceRecipes}' tables keyed by item and meta. A lookup tries the stack's meta, then the wildcard.
 * <p>
 * It returns what vanilla's scan over the tables returns, as long as no key changes its item or meta while it is
 * registered. {@link FurnaceLookup} explains that limit and the flags for it.
 */
public final class FurnaceIndex {

    // Concurrent, because a recipe can join while another thread looks one up
    private final Obj2IntMap<Item> ordinals = Obj2IntMap.concurrentIdentity();
    private final Long2ObjMap<ItemStack> results;
    private final Long2FloatMap experience;

    private FurnaceIndex(Map<ItemStack, ItemStack> smelting, Map<ItemStack, Float> experience) {
        this.results = Long2ObjMap.concurrent(smelting.size());
        this.experience = Long2FloatMap.concurrent(experience.size());
        smelting.forEach(this::addResult);
        experience.forEach(this::addExperience);
    }

    public static FurnaceIndex of(Map<ItemStack, ItemStack> smelting, Map<ItemStack, Float> experience) {
        return new FurnaceIndex(smelting, experience);
    }

    /**
     * {@code FurnaceRecipes.getSmeltingResult}'s scan.
     */
    public static ItemStack scan(Map<ItemStack, ItemStack> smelting, ItemStack stack) {
        ItemStack found = scanned(smelting, stack);
        return found == null ? ItemStack.EMPTY : found;
    }

    /**
     * {@code FurnaceRecipes.getSmeltingExperience}'s scan over the table, NaN when no entry matches.
     */
    public static float scanExperience(Map<ItemStack, Float> experience, ItemStack stack) {
        Float found = scanned(experience, stack);
        return found == null ? Float.NaN : found;
    }

    private static <V> @Nullable V scanned(Map<ItemStack, V> table, ItemStack stack) {
        for (Map.Entry<ItemStack, V> entry : table.entrySet()) {
            ItemStack key = entry.getKey();
            if (key.getItem() == stack.getItem()
                    && (key.getMetadata() == OreDictionary.WILDCARD_VALUE
                            || key.getMetadata() == stack.getMetadata())) {
                return entry.getValue();
            }
        }
        return null;
    }

    public ItemStack result(ItemStack stack) {
        int ordinal = ordinals.getOrDefault(stack.getItem(), -1);
        if (ordinal < 0) {
            return ItemStack.EMPTY;
        }
        ItemStack exact = results.get(ItemMetaKey.of(ordinal, stack.getMetadata()));
        if (exact != null) {
            return exact;
        }
        ItemStack any = results.get(ItemMetaKey.of(ordinal, OreDictionary.WILDCARD_VALUE));
        return any == null ? ItemStack.EMPTY : any;
    }

    /**
     * The table's experience for {@code stack}, NaN when no entry matches.
     */
    public float experience(ItemStack stack) {
        int ordinal = ordinals.getOrDefault(stack.getItem(), -1);
        if (ordinal < 0) {
            return Float.NaN;
        }
        float exact = experience.getOrDefault(ItemMetaKey.of(ordinal, stack.getMetadata()), Float.NaN);
        return Float.isNaN(exact)
                ? experience.getOrDefault(ItemMetaKey.of(ordinal, OreDictionary.WILDCARD_VALUE), Float.NaN)
                : exact;
    }

    /**
     * Adds an entry behind the others. The first entry for an item and meta wins. An exact meta added after a wildcard
     * of the same item is never returned, because vanilla's scan finds the wildcard first.
     */
    synchronized void addResult(ItemStack input, ItemStack output) {
        int ordinal = ordinal(input.getItem());
        if (input.getMetadata() == OreDictionary.WILDCARD_VALUE
                || !results.containsKey(ItemMetaKey.of(ordinal, OreDictionary.WILDCARD_VALUE))) {
            results.putIfAbsent(ItemMetaKey.of(ordinal, input.getMetadata()), output);
        }
    }

    /**
     * {@link #addResult} for the experience table.
     */
    synchronized void addExperience(ItemStack output, float xp) {
        int ordinal = ordinal(output.getItem());
        if (output.getMetadata() == OreDictionary.WILDCARD_VALUE
                || !experience.containsKey(ItemMetaKey.of(ordinal, OreDictionary.WILDCARD_VALUE))) {
            experience.putIfAbsent(ItemMetaKey.of(ordinal, output.getMetadata()), xp);
        }
    }

    private int ordinal(Item item) {
        int ordinal = ordinals.getOrDefault(item, -1);
        if (ordinal < 0) {
            ordinal = ordinals.size();
            ordinals.put(item, ordinal);
        }
        return ordinal;
    }

}
