/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.unify;

import com.cleanroommc.cleanroom.common.crafting.FurnaceLookup;
import com.cleanroommc.cleanroom.label.LabelEntry;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.StrataFixture;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// Installs into the furnace's tables
@ForgeTestRunner.Isolated
public class FoldedFurnaceTest {

    private static final Stratum CODE = Stratum.code("test", false);
    private static final String INPUTS = "{\"labels\":[\"test:metal\",\"test:ore\"],\"replace_inputs\":[\"furnace\"]}";

    private static LabelIndex<ItemStack> ironFirst;
    private static LabelIndex<ItemStack> goldFirst;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        ironFirst = index(Items.IRON_INGOT, Items.GOLD_INGOT);
        goldFirst = index(Items.GOLD_INGOT, Items.IRON_INGOT);
    }

    private static LabelIndex<ItemStack> index(Item first, Item second) {
        return StrataFixture.bake(Labels.ITEM.vein(), List.of(new Deposit<>(new Identifier("test", "metal"), CODE,
                                LabelEntry.builder(Labels.ITEM)
                                        .add(new ItemStack(first))
                                        .add(new ItemStack(second))
                                        .build()),
                        new Deposit<>(new Identifier("test", "ore"), CODE,
                                LabelEntry.builder(Labels.ITEM)
                                        .add(new ItemStack(Blocks.IRON_ORE))
                                        .add(new ItemStack(Blocks.GOLD_ORE))
                                        .build())));
    }

    private static Unification unification(LabelIndex<ItemStack> index, String rules) {
        return Unification.of(index, UnifyRules.read(JsonParser.parseString(rules).getAsJsonObject()));
    }

    private static ItemStack smelt(ItemStack input) {
        return FurnaceRecipes.instance().getSmeltingResult(input);
    }

    /**
     * Puts the furnace back as it was, whatever the test removed. The ores smelt by their exact meta, because vanilla's
     * own every-meta inputs aren't replaced.
     */
    private static void restoring(Runnable test) {
        Map<ItemStack, ItemStack> smelting = new LinkedHashMap<>(FurnaceLookup.baseSmelting());
        Map<ItemStack, Float> experience = new LinkedHashMap<>(FurnaceLookup.baseExperience());
        try {
            FurnaceRecipes.instance().getSmeltingList().keySet().removeIf(FoldedFurnaceTest::ore);
            FurnaceRecipes.instance()
                    .getExperienceList()
                    .keySet()
                    .removeIf(key -> key.getItem() == Items.IRON_INGOT || key.getItem() == Items.GOLD_INGOT);
            FurnaceRecipes.instance()
                    .addSmeltingRecipe(new ItemStack(Blocks.IRON_ORE), new ItemStack(Items.IRON_INGOT), 0.7F);
            FurnaceRecipes.instance()
                    .addSmeltingRecipe(new ItemStack(Blocks.GOLD_ORE), new ItemStack(Items.GOLD_INGOT), 1.0F);
            test.run();
        } finally {
            Integrations.furnace(null);
            FurnaceRecipes furnace = FurnaceRecipes.instance();
            furnace.getSmeltingList().clear();
            furnace.getExperienceList().clear();
            furnace.getSmeltingList().putAll(smelting);
            furnace.getExperienceList().putAll(experience);
        }
    }

    private static boolean ore(ItemStack stack) {
        return stack.getItem() == Item.getItemFromBlock(Blocks.IRON_ORE)
                || stack.getItem() == Item.getItemFromBlock(Blocks.GOLD_ORE);
    }

    private static ItemStack liveOre() {
        List<ItemStack> ores = FurnaceRecipes.instance()
                .getSmeltingList()
                .keySet()
                .stream()
                .filter(FoldedFurnaceTest::ore)
                .toList();
        // Two ores folded into one
        assertThat(ores).hasSize(1);
        return ores.getFirst();
    }

    @ParameterizedTest
    @ValueSource(strings = { "key", "entry", "value", "remove", "replace", "compute" })
    void foldedInputsTrackLiveEditsAcrossReloads(String operation) {
        restoring(() -> {
            Integrations.furnace(unification(ironFirst, INPUTS));
            ItemStack key = liveOre();
            ItemStack replacement = new ItemStack(Items.DIAMOND, 4);
            Map<ItemStack, ItemStack> map = FurnaceRecipes.instance().getSmeltingList();
            boolean replace = operation.equals("replace") || operation.equals("compute");
            switch (operation) {
                case "key" -> map.keySet().remove(key);
                case "entry" -> map.entrySet().remove(Map.entry(key, map.get(key)));
                case "value" -> map.values().remove(map.get(key));
                case "remove" -> map.remove(key);
                case "replace" -> map.replace(key, replacement);
                case "compute" -> map.compute(key, (_, _) -> replacement);
                default -> throw new AssertionError(operation);
            }
            for (int i = 0; i < 6; i++) {
                Integrations.furnace(switch (i % 3) {
                    case 0 -> unification(goldFirst, INPUTS);
                    case 1 -> unification(ironFirst, INPUTS);
                    default -> null;
                });
                for (int lookup = 0; lookup < 2; lookup++) {
                    assertThat(smelt(new ItemStack(Blocks.IRON_ORE))).isSameAs(replace ? replacement : ItemStack.EMPTY);
                    assertThat(smelt(new ItemStack(Blocks.GOLD_ORE))).isSameAs(replace ? replacement : ItemStack.EMPTY);
                }
            }
        });
    }

}
