/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.common.crafting.FurnaceIndex;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class VanillaSmeltingTest {

    private static final Stratum PACK = Stratum.pack(Stratum.Band.STRATA_PACKS, "pack", null, false, 0);

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static VanillaSmelting.Entry decode(String json) {
        return VanillaSmelting.decode(JsonParser.parseString(json));
    }

    @Test
    void addsOverridesExactMetaBeforeWildcardAndReplacesExperience() {
        Map<ItemStack, ItemStack> baseSmelting = new Obj2ObjLinkedMap<ItemStack, ItemStack>().asMap();
        ItemStack wildcardWool = new ItemStack(Items.DYE, 1, OreDictionary.WILDCARD_VALUE);
        ItemStack baseOutput = new ItemStack(Items.IRON_INGOT, 1, 0);
        baseSmelting.put(wildcardWool, baseOutput);

        Map<ItemStack, Float> baseExperience = new Obj2ObjLinkedMap<ItemStack, Float>().asMap();
        baseExperience.put(new ItemStack(Items.GOLD_INGOT, 1, 0), 0.7F);

        VanillaSmelting.Entry add = decode("{\"input\": \"minecraft:dye:1\", \"output\": {\"item\": "
                        + "\"minecraft:gold_ingot\", \"count\": 2}, \"xp\": 1.5}");
        VanillaSmelting.Smelting baked = VanillaSmelting.bake(List.of(new Deposit<>(new Identifier("test", "red_dye"),
                        PACK, add)),
                Labels.ITEM.live());
        VanillaSmelting.Applied applied = baked.apply(baseSmelting, baseExperience);
        FurnaceIndex index = FurnaceIndex.of(applied.smelting(), applied.experience());

        ItemStack red = new ItemStack(Items.DYE, 1, 1);
        ItemStack blue = new ItemStack(Items.DYE, 1, 4);
        assertThat(index.result(red).getItem()).isSameAs(Items.GOLD_INGOT);
        assertThat(index.result(red).getCount()).isEqualTo(2);
        assertThat(index.result(blue).getItem()).isSameAs(Items.IRON_INGOT);
        assertThat(index.experience(new ItemStack(Items.GOLD_INGOT, 1, 0))).isEqualTo(1.5F);
        assertThat(baked.ids()).containsExactly(new Identifier("test", "red_dye"));
    }

    @Test
    void removeRuleWithEmptyLabelDoesNotWipeAllBaseRecipes() {
        Map<ItemStack, ItemStack> baseSmelting = new Obj2ObjLinkedMap<ItemStack, ItemStack>().asMap();
        baseSmelting.put(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.GOLD_INGOT));

        VanillaSmelting.Entry removeMissing = decode("{\"remove\": true, \"input\": \"#test:empty_label\"}");
        VanillaSmelting.Entry removeIron = decode("{\"remove\": true, \"input\": \"minecraft:iron_ingot:0\"}");

        VanillaSmelting.Smelting keepAll = VanillaSmelting.bake(List.of(new Deposit<>(new Identifier("test", "missing"),
                        PACK, removeMissing)),
                Labels.ITEM.vein().empty());
        assertThat(keepAll.apply(baseSmelting, Map.of()).smelting()).hasSize(1);

        VanillaSmelting.Smelting dropIron = VanillaSmelting.bake(List.of(new Deposit<>(new Identifier("test", "iron"),
                        PACK, removeIron)),
                Labels.ITEM.vein().empty());
        assertThat(dropIron.apply(baseSmelting, Map.of()).smelting()).isEmpty();
    }

}
