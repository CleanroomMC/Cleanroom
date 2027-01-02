/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.registries;

import net.minecraft.init.Bootstrap;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModMetadata;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;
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

import java.util.concurrent.TimeUnit;

/**
 * One object holder sweep over vanilla's seven holder classes, after a write to no registry, to blocks only, or to
 * every registry.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class ObjectHolderSweepBenchmark {

    private static final ResourceLocation FROM = new ResourceLocation("bench", "from");
    private static final ResourceLocation TO = new ResourceLocation("bench", "to");

    @Param({ "none", "blocks", "all" }) public String changed;

    private ForgeRegistry<?>[] written;

    @Setup
    public void load() {
        System.setProperty("fml.queryResult", "confirm");
        System.setProperty("fml.doNotBackup", "true");
        Loader.instance();
        Bootstrap.register();
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "bench";
        // the harness finds the holders
        Loader.instance().setupTestHarness(new DummyModContainer(metadata));
        Configurator.setLevel(FMLLog.log.getName(), Level.WARN);
        this.written = switch (this.changed) {
            case "none" -> new ForgeRegistry<?>[0];
            case "blocks" -> new ForgeRegistry<?>[] { RegistryManager.ACTIVE.getRegistry(GameData.BLOCKS) };
            default -> RegistryManager.ACTIVE.registries.values().toArray(ForgeRegistry<?>[]::new);
        };
        ObjectHolderRegistry.INSTANCE.applyObjectHolders();
    }

    @Benchmark
    public void sweep() {
        for (ForgeRegistry<?> registry : this.written) {
            registry.addAlias(FROM, TO);
        }
        ObjectHolderRegistry.INSTANCE.applyObjectHolders();
    }
}
