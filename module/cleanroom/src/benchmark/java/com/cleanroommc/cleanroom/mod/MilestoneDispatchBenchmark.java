/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.discovery.ModSource;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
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

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * One milestone reached in a pack of Forge mods and a few Cleanroom mods, of which one listens.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class MilestoneDispatchBenchmark {

    private final Milestone<Void> milestone = Milestone.mod(new Identifier("bench", "go"), Void.class);

    @Param("270") public int mods;
    @Param("5") public int cleanroom;
    private ForgeLifecycle lifecycle;
    private int calls;

    private static CleanroomModContainer container(String id) {
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse(("{\"id\": \"" + id + "\", \"version\": \"1\", \"name\": \"" + id
                        + "\"}").getBytes(UTF_8),
                ModDescriptor.MOD_FILE, "bench", problems);
        File jar = new File(id + ".jar");
        return new CleanroomModContainer(mod, new ModSource(jar, jar));
    }

    @Setup
    public void build() {
        this.lifecycle = new ForgeLifecycle(null, _ -> { });
        List<ModContainer> containers = new ArrayList<>(this.mods);
        for (int i = 0; i < this.mods - this.cleanroom; i++) {
            ModMetadata metadata = new ModMetadata();
            metadata.modId = "forge" + i;
            containers.add(new DummyModContainer(metadata));
        }
        for (int i = 0; i < this.cleanroom; i++) {
            CleanroomModContainer container = container("cleanroom" + i);
            if (i == 0) {
                container.listen(this.milestone, _ -> this.calls++);
            }
            containers.add(container);
        }
        this.lifecycle.sorted(containers);
    }

    @Benchmark
    public int trigger() {
        this.lifecycle.trigger(this.milestone, null);
        return this.calls;
    }

}
