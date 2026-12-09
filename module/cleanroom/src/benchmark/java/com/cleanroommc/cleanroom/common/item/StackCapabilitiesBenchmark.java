/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.item;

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
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.concurrent.TimeUnit;

/**
 * Making, copying and reading stacks. A stick builds its capabilities on the first read, and a bucket, whose class
 * overrides {@code initCapabilities}, with the stack.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class StackCapabilitiesBenchmark {

    @Param({ "stick", "bucket" }) public String kind;

    private Item item;
    private ItemStack stack;

    @Setup
    public void setUp() {
        Bootstrap.register();
        item = kind.equals("stick") ? Items.STICK : Items.WATER_BUCKET;
        stack = new ItemStack(item);
        stack.hasCapability(null, null);
    }

    @Benchmark
    public ItemStack create() {
        return new ItemStack(item);
    }

    @Benchmark
    public ItemStack copy() {
        return stack.copy();
    }

    /**
     * A stack that already built its capabilities, or found it has none.
     */
    @Benchmark
    public boolean read() {
        return stack.hasCapability(null, null);
    }

    @Benchmark
    public boolean createAndRead() {
        return new ItemStack(item).hasCapability(null, null);
    }

}
