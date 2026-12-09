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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// Registers recipes and ores
@ForgeTestRunner.Isolated
public class CraftingLookupTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static List<IRecipe> candidates(Item item) {
        InventoryCrafting grid = new InventoryCrafting(new Container() {

                    @Override
                    public boolean canInteractWith(EntityPlayer player) {
                        return true;
                    }

                },
                2, 2);
        grid.setInventorySlotContents(3, new ItemStack(item));
        List<IRecipe> candidates = new ArrayList<>();
        CraftingLookup.candidates(grid, null).forEach(candidates::add);
        return candidates;
    }

    @Test
    void rebuildsAfterTheRegistryOrTheOreDictionaryChanges() {
        ItemStack result = new ItemStack(Items.DIAMOND);
        IRecipe stick = new ShapelessRecipes("", result, NonNullList.withSize(1,
                        Ingredient.fromItem(Items.STICK))).setRegistryName(new ResourceLocation("test", "stick"));
        IRecipe ore = new ShapelessOreRecipe(null, result, "rodTest").setRegistryName(new ResourceLocation("test",
                "ore"));
        CraftingLookup.prepare();

        assertThat(candidates(Items.STICK)).doesNotContain(stick);

        ForgeRegistries.RECIPES.register(stick);
        ForgeRegistries.RECIPES.register(ore);

        assertThat(candidates(Items.STICK)).contains(stick);
        assertThat(candidates(Items.BLAZE_ROD)).doesNotContain(ore);

        OreDictionary.registerOre("rodTest", Items.BLAZE_ROD);

        assertThat(candidates(Items.BLAZE_ROD)).contains(ore);
    }

}
