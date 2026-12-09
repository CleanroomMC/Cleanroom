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

import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// Changes and clears the furnace's tables
@ForgeTestRunner.Isolated
public class FurnaceIndexTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static ItemStack stack(Item item, int meta) {
        return new ItemStack(item, 1, meta);
    }

    private static void assertScansAlike(Map<ItemStack, ItemStack> smelting, List<ItemStack> lookups) {
        FurnaceIndex index = FurnaceIndex.of(smelting, Map.of());
        for (ItemStack lookup : lookups) {
            assertThat(index.result(lookup)).isSameAs(FurnaceIndex.scan(smelting, lookup));
        }
    }

    @Test
    void theFirstEntryWinsAsVanillasScanFindsIt() {
        ItemStack first = new ItemStack(Items.DIAMOND);
        ItemStack second = new ItemStack(Items.EMERALD);
        ItemStack any = new ItemStack(Items.GOLD_INGOT);
        ItemStack exact = new ItemStack(Items.IRON_INGOT);
        Map<ItemStack, ItemStack> smelting = new LinkedHashMap<>();
        smelting.put(stack(Items.COAL, 0), first);
        smelting.put(stack(Items.COAL, 0), second);
        // The scan meets the wildcard before the exact meta under it
        smelting.put(stack(Items.DYE, OreDictionary.WILDCARD_VALUE), any);
        smelting.put(stack(Items.DYE, 2), exact);
        // An exact meta before the wildcard keeps its meta
        smelting.put(stack(Items.FISH, 1), exact);
        smelting.put(stack(Items.FISH, OreDictionary.WILDCARD_VALUE), any);
        FurnaceIndex index = FurnaceIndex.of(smelting, Map.of());

        assertThat(index.result(stack(Items.COAL, 0))).isSameAs(first);
        assertThat(index.result(stack(Items.DYE, 2))).isSameAs(any);
        assertThat(index.result(stack(Items.FISH, 1))).isSameAs(exact);
        assertThat(index.result(stack(Items.FISH, 3))).isSameAs(any);
        assertThat(index.result(new ItemStack(Items.STICK))).isSameAs(ItemStack.EMPTY);
        assertThat(index.result(ItemStack.EMPTY)).isSameAs(ItemStack.EMPTY);
        assertScansAlike(smelting, List.of(stack(Items.COAL, 0), stack(Items.COAL, 1), stack(Items.DYE, 2), stack(
                                Items.DYE, 5),
                        stack(Items.FISH, 1), stack(Items.FISH, 3), stack(Items.FISH, OreDictionary.WILDCARD_VALUE)));
    }

    @Test
    void experienceComesFromTheItemFirstAndThenTheTable() {
        Item glowing = new Item() {

            @Override
            public float getSmeltingExperience(ItemStack item) {
                return 2.5F;
            }

        };
        Map<ItemStack, Float> experience = new LinkedHashMap<>();
        experience.put(stack(Items.COAL, OreDictionary.WILDCARD_VALUE), 0.15F);
        experience.put(stack(Items.COAL, 1), 9.0F);
        FurnaceIndex index = FurnaceIndex.of(Map.of(), experience);
        assertThat(index.experience(stack(Items.COAL, 1))).isEqualTo(0.15F);
        assertThat(index.experience(new ItemStack(Items.STICK))).isNaN();

        FurnaceRecipes furnace = FurnaceRecipes.instance();
        furnace.getExperienceList().put(new ItemStack(glowing), 0.1F);
        assertThat(furnace.getSmeltingExperience(new ItemStack(glowing))).isEqualTo(2.5F);
        assertThat(furnace.getSmeltingExperience(new ItemStack(Items.IRON_INGOT))).isEqualTo(0.7F);
        assertThat(furnace.getSmeltingExperience(new ItemStack(Items.IRON_INGOT))).isEqualTo(0.7F);
        assertThat(furnace.getSmeltingExperience(new ItemStack(Items.STICK))).isZero();
    }

    @Test
    void writesThroughTheMapReachTheLookupAndTheBaseTable() {
        FurnaceRecipes furnace = FurnaceRecipes.instance();
        Map<ItemStack, ItemStack> smelting = furnace.getSmeltingList();
        ItemStack stick = new ItemStack(Items.STICK);
        ItemStack diamond = new ItemStack(Items.DIAMOND);
        // Twice each, because the first lookup after a change scans and the second rebuilds the index
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(ItemStack.EMPTY);
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(ItemStack.EMPTY);

        smelting.put(stick, diamond);
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(diamond);
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(diamond);
        assertThat(FurnaceLookup.baseSmelting()).containsKey(stick);

        ItemStack emerald = new ItemStack(Items.EMERALD);
        for (Map.Entry<ItemStack, ItemStack> entry : smelting.entrySet()) {
            if (entry.getKey() == stick) {
                entry.setValue(emerald);
            }
        }
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(emerald);
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(emerald);
        assertThat(FurnaceLookup.baseSmelting().get(stick)).isSameAs(emerald);

        smelting.remove(stick);
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(ItemStack.EMPTY);
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(ItemStack.EMPTY);
        assertThat(FurnaceLookup.baseSmelting()).doesNotContainKey(stick);

        ItemStack ore = new ItemStack(Blocks.IRON_ORE);
        for (Iterator<Map.Entry<ItemStack, ItemStack>> it = smelting.entrySet().iterator(); it.hasNext();) {
            if (it.next().getKey().getItem() == ore.getItem()) {
                it.remove();
            }
        }
        assertThat(furnace.getSmeltingResult(ore)).isSameAs(ItemStack.EMPTY);
        assertThat(furnace.getSmeltingResult(ore)).isSameAs(ItemStack.EMPTY);
        assertThat(furnace.getSmeltingResult(new ItemStack(Blocks.GOLD_ORE)).getItem()).isSameAs(Items.GOLD_INGOT);

        FurnaceLookup.install(Map.of(stick, diamond), Map.of(), Map.of(), Map.of());
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(diamond);
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(diamond);
        assertThat(FurnaceLookup.baseSmelting()).doesNotContainKey(stick).isNotEmpty();

        smelting.clear();
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(ItemStack.EMPTY);
        assertThat(furnace.getSmeltingResult(new ItemStack(Blocks.GOLD_ORE))).isSameAs(ItemStack.EMPTY);
        assertThat(FurnaceLookup.baseSmelting()).isEmpty();
    }

    @Test
    void recipesThatJoinABuiltIndexAnswerAsAScanDoes() {
        FurnaceRecipes furnace = FurnaceRecipes.instance();
        Map<ItemStack, ItemStack> smelting = furnace.getSmeltingList();
        furnace.getSmeltingResult(ItemStack.EMPTY);
        furnace.getSmeltingResult(ItemStack.EMPTY);
        List<ItemStack> keys = List.of(stack(Items.SKULL, 1), stack(Items.SKULL, OreDictionary.WILDCARD_VALUE), stack(
                        Items.SKULL, 2),
                stack(Items.SKULL, 1), stack(Items.BANNER, OreDictionary.WILDCARD_VALUE), stack(Items.BANNER, 3));
        for (ItemStack key : keys) {
            ItemStack output = new ItemStack(Items.EMERALD);
            smelting.put(key, output);
            furnace.getExperienceList().put(output, 0.5F);
            for (ItemStack lookup : keys) {
                assertThat(furnace.getSmeltingResult(lookup)).isSameAs(FurnaceIndex.scan(smelting, lookup));
            }
            assertThat(furnace.getSmeltingExperience(output)).isEqualTo(0.5F);
        }
        smelting.keySet().removeAll(keys);
        for (int i = 0; i < 2; i++) {
            assertThat(furnace.getSmeltingResult(keys.getFirst())).isSameAs(ItemStack.EMPTY);
        }
    }

    @Test
    void aTableAModSwappedThroughReflectionIsScanned() {
        FurnaceRecipes furnace = FurnaceRecipes.instance();
        ImagineBreaker breaker = Index.get();
        Field field = breaker.declaredField(FurnaceRecipes.class, "smeltingList");
        Object original = breaker.get(furnace, field);
        ItemStack stick = new ItemStack(Items.STICK);
        ItemStack diamond = new ItemStack(Items.DIAMOND);
        breaker.set(furnace, field, new HashMap<>(Map.of(stick, diamond)));
        try {
            assertThat(FurnaceLookup.tracked()).isFalse();
            assertThat(furnace.getSmeltingResult(stick)).isSameAs(diamond);
            assertThat(furnace.getSmeltingResult(stick)).isSameAs(diamond);
        } finally {
            breaker.set(furnace, field, original);
        }
        assertThat(FurnaceLookup.tracked()).isTrue();
        assertThat(furnace.getSmeltingResult(stick)).isSameAs(ItemStack.EMPTY);
    }

}
