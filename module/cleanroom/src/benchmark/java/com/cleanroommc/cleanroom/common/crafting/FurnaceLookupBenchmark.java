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
import net.minecraft.item.crafting.FurnaceRecipes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * The furnace's lookups against vanilla's scans over plain hash maps. {@code register} adds every recipe to empty
 * tables, each after the conflict check that {@code addSmeltingRecipe} makes. {@code replace} removes one recipe of a
 * full table and adds it again, as scripts do. {@code result} and {@code experience} look up one registered stack once
 * the tables no longer change.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class FurnaceLookupBenchmark {

    private final List<ItemStack> inputs = new ArrayList<>();
    private final List<ItemStack> outputs = new ArrayList<>();
    private final Map<ItemStack, ItemStack> smelting = new HashMap<>();
    private final Map<ItemStack, Float> experience = new HashMap<>();

    @Param({ "500", "2000", "5000" }) public int recipes;

    private FurnaceRecipes furnace;
    private int next;

    @Setup
    public void setup() {
        Bootstrap.register();
        List<Item> items = new ArrayList<>();
        Item.REGISTRY.forEach(items::add);
        items.removeIf(item -> new ItemStack(item).isEmpty());
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < recipes; i++) {
            order.add(i);
        }
        Collections.shuffle(order, new Random(7));
        for (int i : order) {
            inputs.add(new ItemStack(items.get(i % items.size()), 1, i / items.size()));
            outputs.add(new ItemStack(items.get(i % items.size()), 1, 100 + i / items.size()));
        }
        furnace = FurnaceRecipes.instance();
        register();
        registerScan();
    }

    @Benchmark
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    public int register() {
        furnace.getSmeltingList().clear();
        furnace.getExperienceList().clear();
        for (int i = 0; i < recipes; i++) {
            furnace.addSmeltingRecipe(inputs.get(i), outputs.get(i), 0.5F);
        }
        return furnace.getSmeltingList().size();
    }

    @Benchmark
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    public int registerScan() {
        smelting.clear();
        experience.clear();
        for (int i = 0; i < recipes; i++) {
            addScan(i);
        }
        return smelting.size();
    }

    @Benchmark
    public void replace() {
        int i = next();
        furnace.getSmeltingList().remove(inputs.get(i));
        furnace.addSmeltingRecipe(inputs.get(i), outputs.get(i), 0.5F);
    }

    @Benchmark
    public void replaceScan() {
        int i = next();
        smelting.remove(inputs.get(i));
        addScan(i);
    }

    @Benchmark
    public ItemStack result() {
        return FurnaceLookup.result(furnace, inputs.get(next()));
    }

    @Benchmark
    public ItemStack resultScan() {
        return FurnaceIndex.scan(smelting, inputs.get(next()));
    }

    @Benchmark
    public float experience() {
        return FurnaceLookup.experience(furnace, outputs.get(next()));
    }

    @Benchmark
    public float experienceScan() {
        return FurnaceIndex.scanExperience(experience, outputs.get(next()));
    }

    private int next() {
        next = next + 1 == recipes ? 0 : next + 1;
        return next;
    }

    private void addScan(int i) {
        if (FurnaceIndex.scan(smelting, inputs.get(i)) == ItemStack.EMPTY) {
            smelting.put(inputs.get(i), outputs.get(i));
            experience.put(outputs.get(i), 0.5F);
        }
    }

}
