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

import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@code CraftingManager}'s lookups through a {@link CraftingIndex} of the recipe registry. The index rebuilds on the
 * first lookup after the registry, the ore dictionary or an ingredient changed.
 * <p>
 * {@code -Dcleanroom.crafting.scan=true} tries every recipe as vanilla does. {@code -Dcleanroom.crafting.verify=true}
 * looks up both ways, logs every grid where they disagree, and keeps the scan's answer.
 */
public final class CraftingLookup {

    private static final boolean SCAN = Boolean.getBoolean("cleanroom.crafting.scan");
    private static final boolean VERIFY = Boolean.getBoolean("cleanroom.crafting.verify");
    private static final AtomicInteger CHANGES = new AtomicInteger();

    private static volatile @Nullable Built built;

    private CraftingLookup() { }

    /**
     * Iterated by {@code CraftingManager}'s lookups in place of the registry. They still call {@code matches} on each
     * recipe in registry order, so mods that redirect that call keep working.
     */
    public static Iterable<IRecipe> candidates(InventoryCrafting grid, World world) {
        if (SCAN) {
            return CraftingManager.REGISTRY;
        }
        CraftingIndex index = index();
        if (VERIFY) {
            verify(index, grid, world);
            return CraftingManager.REGISTRY;
        }
        return index.candidates(grid);
    }

    /**
     * {@code OreDictionary} and {@code Ingredient.invalidateAll}, for changes the registry's version can't see. Code that
     * changes a registered recipe's ingredients or shape in place calls it too.
     */
    public static void invalidate() {
        CHANGES.incrementAndGet();
    }

    /**
     * Changes on every {@link #invalidate}, so an ingredient made of others can cache against it.
     */
    public static int revision() {
        return CHANGES.get();
    }

    /**
     * Builds the index before the first lookup needs it.
     */
    public static void prepare() {
        if (!SCAN) {
            index();
        }
    }

    private static CraftingIndex index() {
        @SuppressWarnings("unchecked")
        ForgeRegistry<IRecipe> registry = (ForgeRegistry<IRecipe>) ForgeRegistries.RECIPES;
        long stamp = stamp(registry);
        Built current = built;
        if (current != null && current.stamp() == stamp) {
            return current.index();
        }
        long start = System.nanoTime();
        List<IRecipe> recipes = new ArrayList<>();
        registry.forEach(recipes::add);
        CraftingIndex index = CraftingIndex.of(recipes);
        // A write that raced the build leaves the old stamp in place, so the next lookup builds again
        if (stamp(registry) == stamp) {
            built = new Built(index, stamp);
        }
        CleanroomLog.crafting()
                .info("Indexed {} recipes in {} ms, {} of them tried on every lookup", index.size(),
                        (System.nanoTime() - start) / 1_000_000, index.scanned());
        return index;
    }

    private static long stamp(ForgeRegistry<IRecipe> registry) {
        return (long) registry.changes() << 32 | CHANGES.get() & 0xFFFFFFFFL;
    }

    private static void verify(CraftingIndex index, InventoryCrafting grid, World world) {
        IRecipe indexed = index.find(grid, world);
        IRecipe scanned = null;
        for (IRecipe recipe : CraftingManager.REGISTRY) {
            if (recipe.matches(grid, world)) {
                scanned = recipe;
                break;
            }
        }
        if (indexed != scanned) {
            StringJoiner stacks = new StringJoiner(", ", "[", "]");
            for (int slot = 0; slot < grid.getSizeInventory(); slot++) {
                ItemStack stack = grid.getStackInSlot(slot);
                stacks.add(stack.isEmpty() ? "-" : stack.getItem().getRegistryName() + "@" + stack.getMetadata());
            }
            CleanroomLog.crafting()
                    .warn("The crafting index found {} where a scan finds {}, in a {}x{} grid of {}",
                            indexed == null ? null : indexed.getRegistryName(),
                            scanned == null ? null : scanned.getRegistryName(), grid.getWidth(), grid.getHeight(),
                            stacks);
        }
    }

    private record Built(CraftingIndex index, long stamp) { }

}
