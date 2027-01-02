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

import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@code FurnaceRecipes}' lookups through a {@link FurnaceIndex} of its {@link FurnaceTable}s. A recipe that code adds
 * joins the index, and any other change to a table rebuilds it.
 * <p>
 * The index expects that a key keeps its item and meta while it is registered. Vanilla's scan notices a key whose
 * meta changed in place and the index doesn't, until something else rebuilds it. Take the entry out, change the stack
 * and put it back instead. For a pack with a mod that does otherwise, {@code -Dcleanroom.furnace.verify=true} looks up
 * both ways, logs every stack where they disagree and keeps the scan's answer, and
 * {@code -Dcleanroom.furnace.scan=true} only scans, as vanilla does.
 */
public final class FurnaceLookup {

    private static final boolean SCAN = Boolean.getBoolean("cleanroom.furnace.scan");
    private static final boolean VERIFY = Boolean.getBoolean("cleanroom.furnace.verify");
    private static final AtomicInteger CHANGES = new AtomicInteger();

    private static volatile @Nullable Built built;
    // Whether a lookup has used the full scan since the last change other than an added recipe
    private static volatile boolean scanned;

    private FurnaceLookup() { }

    /**
     * {@code FurnaceRecipes.getSmeltingResult}.
     */
    public static ItemStack result(FurnaceRecipes furnace, ItemStack stack) {
        FurnaceIndex index = SCAN ? null : index(furnace);
        if (index != null && !VERIFY) {
            return index.result(stack);
        }
        ItemStack scan = FurnaceIndex.scan(live(furnace.getSmeltingList()), stack);
        if (index != null) {
            verify("result", stack, index.result(stack), scan);
        }
        return scan;
    }

    /**
     * {@code FurnaceRecipes.getSmeltingExperience}, after the item's own experience.
     */
    public static float experience(FurnaceRecipes furnace, ItemStack stack) {
        FurnaceIndex index = SCAN ? null : index(furnace);
        float xp;
        if (index != null && !VERIFY) {
            xp = index.experience(stack);
        } else {
            xp = FurnaceIndex.scanExperience(live(furnace.getExperienceList()), stack);
            if (index != null) {
                verify("experience", stack, index.experience(stack), xp);
            }
        }
        return Float.isNaN(xp) ? 0.0F : xp;
    }

    /**
     * Whether both tables are still Cleanroom's. A mod that replaced a field of {@code FurnaceRecipes} through
     * reflection gets scans, and no unification.
     */
    public static boolean tracked() {
        FurnaceRecipes furnace = FurnaceRecipes.instance();
        return furnace.getSmeltingList() instanceof FurnaceTable<?>
                && furnace.getExperienceList() instanceof FurnaceTable<?>;
    }

    public static Map<ItemStack, ItemStack> baseSmelting() {
        return table(FurnaceRecipes.instance().getSmeltingList()).base();
    }

    public static Map<ItemStack, Float> baseExperience() {
        return table(FurnaceRecipes.instance().getExperienceList()).base();
    }

    /**
     * Replaces both live tables, keeping their base tables as code left them.
     *
     * @param inputs  the other base inputs each live input represents
     * @param outputs the other base experience keys each live output represents
     */
    public static void install(Map<ItemStack, ItemStack> smelting, Map<ItemStack, List<ItemStack>> inputs,
            Map<ItemStack, Float> experience, Map<ItemStack, List<ItemStack>> outputs) {
        FurnaceRecipes furnace = FurnaceRecipes.instance();
        table(furnace.getSmeltingList()).install(smelting, inputs);
        table(furnace.getExperienceList()).install(experience, outputs);
        invalidate();
    }

    /**
     * Called by a {@link FurnaceTable} on every change that isn't a new entry.
     */
    static void invalidate() {
        scanned = false;
        CHANGES.incrementAndGet();
    }

    /**
     * Called by a {@link FurnaceTable} once it holds a new entry. Forge looks up every recipe code adds, so rebuilding
     * or scanning on each would cost the square of the recipes at startup.
     */
    static void appended(FurnaceTable<?> table, ItemStack key, Object value) {
        Built current = built;
        if (current != null && current.changes() == CHANGES.get()) {
            if (table == current.smelting()) {
                current.index().addResult(key, (ItemStack) value);
                return;
            }
            if (table == current.experience()) {
                current.index().addExperience(key, (Float) value);
                return;
            }
        }
        // Adding recipes leaves scanned unchanged so it cannot delay a pending rebuild
        CHANGES.incrementAndGet();
    }

    private static <V> FurnaceTable<V> table(Map<ItemStack, V> table) {
        return (FurnaceTable<V>) table;
    }

    private static <V> Map<ItemStack, V> live(Map<ItemStack, V> table) {
        return table instanceof FurnaceTable<V> tracked ? tracked.snapshot() : table;
    }

    /**
     * Null when the lookup should scan.
     */
    private static @Nullable FurnaceIndex index(FurnaceRecipes furnace) {
        if (!(furnace.getSmeltingList() instanceof FurnaceTable<ItemStack> smelting)
                || !(furnace.getExperienceList() instanceof FurnaceTable<Float> experience)) {
            return null;
        }
        int changes = CHANGES.get();
        Built current = built;
        if (current != null
                && current.changes() == changes
                && current.smelting() == smelting
                && current.experience() == experience) {
            return current.index();
        }
        // Code that removes recipes between lookups would otherwise rebuild on every one, which costs more than a scan
        if (!scanned) {
            scanned = true;
            return null;
        }
        FurnaceIndex index = FurnaceIndex.of(smelting.snapshot(), experience.snapshot());
        // A write that raced the build leaves the old count in place, so the next lookup builds again
        if (CHANGES.get() == changes) {
            built = new Built(index, changes, smelting, experience);
        }
        return index;
    }

    private static void verify(String lookup, ItemStack stack, Object indexed, Object scanned) {
        boolean same = indexed instanceof ItemStack held ? held == scanned : Objects.equals(indexed, scanned);
        if (!same) {
            CleanroomLog.crafting()
                    .warn("The furnace index found {} {} where a scan finds {}, for {}@{}", lookup, indexed, scanned,
                            stack.getItem().getRegistryName(), stack.getMetadata());
        }
    }

    private record Built(FurnaceIndex index,
            int changes,
            FurnaceTable<ItemStack> smelting,
            FurnaceTable<Float> experience) { }

}
