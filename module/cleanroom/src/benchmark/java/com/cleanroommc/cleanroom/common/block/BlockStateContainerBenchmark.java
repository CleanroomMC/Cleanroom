/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.block;

import com.google.common.collect.ImmutableMap;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.properties.PropertyBool;
import net.minecraft.block.properties.PropertyDirection;
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.properties.PropertyInteger;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.EnumDyeColor;
import net.minecraftforge.common.property.IUnlistedProperty;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * A machine-like block of 6 facings, 16 colours, 4 tiers and a lit flag, 768 states, built and walked through
 * {@link BlockStateContainer} and through vanilla's eager per-state tables.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class BlockStateContainerBenchmark {

    private static final PropertyDirection FACING = PropertyDirection.create("facing");
    private static final PropertyEnum<EnumDyeColor> COLOR = PropertyEnum.create("color", EnumDyeColor.class);
    private static final PropertyInteger TIER = PropertyInteger.create("tier", 0, 3);
    private static final PropertyBool LIT = PropertyBool.create("lit");
    private static final IProperty<?>[] PROPERTIES = { FACING, COLOR, TIER, LIT };

    private Block block;
    private List<IBlockState> linked;
    private List<IBlockState> eager;

    /**
     * A container whose states override how the table is built, so they get vanilla's tables as it made them.
     */
    private static BlockStateContainer eager(Block block) {
        class Eager extends BlockStateContainer.StateImplementation {

            Eager(Block block, ImmutableMap<IProperty<?>, Comparable<?>> properties) {
                super(block, properties);
            }

            @Override
            public void buildPropertyValueTable(Map<Map<IProperty<?>, Comparable<?>>, BlockStateContainer.StateImplementation> states) {
                super.buildPropertyValueTable(states);
            }

        }
        return new BlockStateContainer(block, PROPERTIES) {

            @Override
            protected StateImplementation createState(Block block, ImmutableMap<IProperty<?>, Comparable<?>> properties,
                    @Nullable ImmutableMap<IUnlistedProperty<?>, Optional<?>> unlisted) {
                return new Eager(block, properties);
            }

        };
    }

    private static void walk(List<IBlockState> states, Blackhole blackhole) {
        for (int i = 0; i < states.size(); i++) {
            IBlockState state = states.get(i);
            blackhole.consume(state.withProperty(COLOR, EnumDyeColor.byMetadata(i & 15)));
            blackhole.consume(state.withProperty(TIER, i & 3));
            blackhole.consume(state.withProperty(LIT, (i & 1) == 0));
        }
    }

    @Setup
    public void setup() {
        Bootstrap.register();
        this.block = new Block(Material.ROCK);
        this.linked = new BlockStateContainer(this.block, PROPERTIES).getValidStates();
        this.eager = eager(this.block).getValidStates();
    }

    @Benchmark
    public BlockStateContainer buildLinked() {
        return new BlockStateContainer(this.block, PROPERTIES);
    }

    @Benchmark
    public BlockStateContainer buildEager() {
        return eager(this.block);
    }

    @Benchmark
    public void getValue(Blackhole blackhole) {
        for (IBlockState state : this.linked) {
            blackhole.consume(state.getValue(FACING));
            blackhole.consume(state.getValue(COLOR));
            blackhole.consume(state.getValue(LIT));
        }
    }

    @Benchmark
    public void withPropertyLinked(Blackhole blackhole) {
        walk(this.linked, blackhole);
    }

    @Benchmark
    public void withPropertyEager(Blackhole blackhole) {
        walk(this.eager, blackhole);
    }

}
