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

import com.cleanroommc.cleanroom.strata.Veins;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;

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
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Cost of asking an item's labels when {@code tests} elements test its NBT, each in its own label and by a stored
 * enchantment, as an enchanted book has them. {@code hit} asks the label of the last test, {@code plain} a label that
 * holds the item whatever its tag, and {@code of} for every label on the stack. {@code bake} builds the index.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class LabelBenchmark {

    @Benchmark
    public boolean hit(Books books) {
        return books.index.has(books.last, books.stack);
    }

    @Benchmark
    public boolean plain(Books books) {
        return books.index.has(books.any, books.stack);
    }

    @Benchmark
    public Set<Label<ItemStack>> of(Books books) {
        return books.index.of(books.stack);
    }

    @Benchmark
    public LabelIndex<ItemStack> bake(Books books) {
        return Veins.bake(Labels.ITEM.vein(), books.entries);
    }

    @State(Scope.Benchmark)
    public static class Books {

        @Param({ "0", "1", "10", "200" }) public int tests;

        private List<Deposit<LabelEntry<ItemStack>>> entries;
        private LabelIndex<ItemStack> index;
        private Label<ItemStack> any;
        private Label<ItemStack> last;
        private ItemStack stack;

        private static ItemStack book(int enchantment) {
            NBTTagCompound tag = new NBTTagCompound();
            tag.setInteger("StoredEnchantment", enchantment);
            tag.setInteger("lvl", 1);
            ItemStack stack = new ItemStack(Items.ENCHANTED_BOOK);
            stack.setTagCompound(tag);
            return stack;
        }

        @Setup
        public void setUp() {
            System.setProperty("forge.disableVanillaGameData", "false");
            Bootstrap.register();
            Stratum code = Stratum.code("code", false);
            any = Labels.ITEM.label("bench:any");
            last = Labels.ITEM.label("bench:book_" + Math.max(0, tests - 1));
            entries = new ArrayList<>();
            entries.add(new Deposit<>(any.id(), code,
                    LabelEntry.builder(Labels.ITEM).add(new ItemStack(Items.ENCHANTED_BOOK)).build()));
            for (int i = 0; i < tests; i++) {
                ItemStack book = book(i);
                entries.add(new Deposit<>(new Identifier("bench", "book_" + i), code,
                        LabelEntry.builder(Labels.ITEM).add(book, NbtTest.contains(book.getTagCompound())).build()));
            }
            index = Veins.bake(Labels.ITEM.vein(), entries);
            stack = book(Math.max(0, tests - 1));
        }

    }

}
