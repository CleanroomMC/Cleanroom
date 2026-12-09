/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraft.init.Bootstrap;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Cost of OreDictionary reads while ore writes wait for the next label index, as they do through mod loading.
 * {@code has} is {@code OreIngredient.apply}, {@code ids} is {@code OreDictionary.getOreIDs}. The writes spread over a
 * fifth as many items, so each item holds a few ore names, like a big pack's.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class OreLabelsBenchmark {

    @Benchmark
    public boolean has(Pending pending) {
        int at = pending.next();
        return pending.ingredients[at].apply(pending.stacks[at]);
    }

    @Benchmark
    public int[] ids(Pending pending) {
        return OreDictionary.getOreIDs(pending.stacks[pending.next()]);
    }

    @State(Scope.Benchmark)
    public static class Pending {

        @Param({ "1000", "10000", "40000" }) public int writes;

        private ItemStack[] stacks;
        private OreIngredient[] ingredients;
        private int next;

        @Setup
        public void setUp() {
            System.setProperty("forge.disableVanillaGameData", "false");
            Bootstrap.register();
            Random random = new Random(1122);
            List<Item> items = new ArrayList<>();
            for (int i = 0; i < writes / 5; i++) {
                Item item = new Item();
                ForgeRegistries.ITEMS.register(item.setRegistryName(new ResourceLocation("bench_ore_item_" + i)));
                items.add(item);
            }
            List<String> ores = new ArrayList<>();
            for (int i = 0; i < writes / 2; i++) {
                ores.add("benchOre" + i);
            }
            for (int i = 0; i < writes; i++) {
                OreDictionary.registerOre(ores.get(random.nextInt(ores.size())),
                        new ItemStack(items.get(random.nextInt(items.size()))));
            }
            stacks = new ItemStack[1024];
            ingredients = new OreIngredient[1024];
            for (int i = 0; i < stacks.length; i++) {
                stacks[i] = new ItemStack(items.get(random.nextInt(items.size())));
                ingredients[i] = new OreIngredient(ores.get(random.nextInt(ores.size())));
            }
        }

        private int next() {
            return next = next + 1 & 1023;
        }

    }

}
