/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common;

import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.MarshalException;
import com.cleanroommc.cleanroom.util.BytesWriter;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.IngredientNBT;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MinecraftMarshalsTest {

    @BeforeAll
    static void bootstrap() {
        MinecraftMarshals.init();
        Bootstrap.register();
    }

    private static <T> T roundTrip(Marshal<T> marshal, T value) {
        return marshal.fromBytes(marshal.toBytes(value));
    }

    @Test
    void registryValuesUseNamesAndRejectMissingEntries() {
        assertThat(MinecraftMarshals.ITEM.toBytes(Items.STICK)).isEqualTo(MinecraftMarshals.RESOURCE_LOCATION.toBytes(
                new ResourceLocation("minecraft", "stick")));
        assertThat(roundTrip(MinecraftMarshals.BLOCK, Blocks.STONE)).isSameAs(Blocks.STONE);
        assertThat(roundTrip(MinecraftMarshals.BIOME, Biomes.PLAINS)).isSameAs(Biomes.PLAINS);
        assertThatThrownBy(() -> MinecraftMarshals.ITEM.fromBytes(MinecraftMarshals.RESOURCE_LOCATION.toBytes(
                new ResourceLocation("test:missing"))))
                .isInstanceOf(MarshalException.class)
                .hasMessageContaining("Unknown Item");
        assertThatThrownBy(() -> MinecraftMarshals.ITEM.toBytes(new Item()))
                .isInstanceOf(MarshalException.class)
                .hasMessageContaining("Unregistered Item");
    }

    @Test
    void stacksPreserveFullCountsTagsAndCapabilities() {
        NBTTagCompound caps = new NBTTagCompound();
        caps.setString("test:cap", "data");
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("test", "stack");
        ItemStack item = new ItemStack(Items.DIAMOND_PICKAXE, 256, 42_000, caps);
        item.setTagCompound(tag);
        ItemStack copy = roundTrip(Marshal.of(ItemStack.class), item);
        assertThat(copy.getItem()).isSameAs(item.getItem());
        assertThat(copy.getCount()).isEqualTo(256);
        assertThat(copy.getItemDamage()).isEqualTo(42_000);
        assertThat(copy.getTagCompound()).isEqualTo(tag);
        assertThat(copy.serializeNBT().getCompoundTag("ForgeCaps")).isEqualTo(caps);
        assertThat(MinecraftMarshals.ITEM_STACK.toBytes(ItemStack.EMPTY)).containsExactly(0);
        assertThat(roundTrip(MinecraftMarshals.ITEM_STACK, ItemStack.EMPTY)).isSameAs(ItemStack.EMPTY);

        FluidStack fluid = new FluidStack(FluidRegistry.WATER, 1250, tag);
        FluidStack decoded = roundTrip(Marshal.of(FluidStack.class), fluid);
        assertThat(decoded.getFluid()).isSameAs(FluidRegistry.WATER);
        assertThat(decoded.amount).isEqualTo(1250);
        assertThat(decoded.tag).isEqualTo(tag);
    }

    @Test
    void ingredientsPreserveWildcardNbtAndOreDictionaryMatching() {
        Ingredient wildcard = Ingredient.fromItem(Item.getItemFromBlock(Blocks.WOOL));
        ItemStack taggedStack = new ItemStack(Items.APPLE);
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("test", "ingredient");
        taggedStack.setTagCompound(tag);
        String oreName = "ingotCleanroomMarshalTest";
        OreDictionary.registerOre(oreName, Items.IRON_INGOT);
        Ingredient compound = new CompoundIngredient(List.of(wildcard, new IngredientNBT(taggedStack),
                new OreIngredient(oreName)));
        Ingredient decoded = roundTrip(Marshal.of(Ingredient.class), compound);

        assertThat(decoded.apply(new ItemStack(Blocks.WOOL, 1, 25))).isTrue();
        assertThat(decoded.apply(taggedStack.copy())).isTrue();
        assertThat(decoded.apply(new ItemStack(Items.APPLE))).isFalse();
        assertThat(decoded.apply(new ItemStack(Items.IRON_INGOT))).isTrue();
        assertThat(roundTrip(MinecraftMarshals.INGREDIENT, Ingredient.EMPTY)).isSameAs(Ingredient.EMPTY);
        assertThatThrownBy(() -> MinecraftMarshals.INGREDIENT.toBytes(new Ingredient(0) { }))
                .isInstanceOf(MarshalException.class)
                .hasMessageContaining("No default encoding");
    }

    @Test
    void ingredientReadLimitsNesting() {
        BytesWriter encoded = new BytesWriter();
        for (int i = 0; i < 65; i++) {
            encoded.int8(4).varUnsignedInt(1);
        }
        encoded.int8(0);
        assertThatThrownBy(() -> MinecraftMarshals.INGREDIENT.fromBytes(encoded.toArray()))
                .isInstanceOf(MarshalException.class)
                .hasMessageContaining("nested too deeply");
    }

}
