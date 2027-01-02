/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.util.ResourceLocation;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Asks a manager over the 1.12.2 client's assets jar, passed as {@code -Dassets}, for each of its block and item models
 * as model loading does. {@code read} opens and reads each model, {@code all} lists each through
 * {@code getAllResources}, and {@code miss} asks whether each model has an armature, which none has.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class VanillaAssetsBenchmark {

    @Param({ "read", "all", "miss" }) public String op;

    private StrataResourceManager manager;
    private List<String> models;

    @Setup
    public void setUp() throws IOException {
        String assets = System.getProperty("assets");
        if (assets == null) {
            throw new IllegalStateException("Pass the 1.12.2 client's assets jar with -jvmArgsAppend -Dassets=<path>");
        }
        try (FileSystem fs = FileSystems.newFileSystem(Path.of(assets)); Stream<Path> files = Files.walk(
                fs.getPath("/assets/minecraft/models"))) {
            models = files.map(Path::toString)
                    .filter(name -> name.endsWith(".json"))
                    .map(name -> name.substring("/assets/minecraft/models/".length(), name.length() - ".json".length()))
                    .toList();
        }
        manager = new StrataResourceManager(Map.of(), new MetadataSerializer());
        IResourcePack pack = new FileResourcePack(new File(assets));
        manager.begin();
        manager.add(pack, pack.getResourceDomains());
        manager.publish(false);
    }

    @TearDown
    public void tearDown() {
        manager.begin();
        manager.publish(false);
    }

    @Benchmark
    public long lookup() throws IOException {
        long found = 0;
        for (String model : models) {
            switch (op) {
                case "read" -> {
                    try (IResource resource = manager.getResource(new ResourceLocation("minecraft",
                            "models/" + model + ".json"))) {
                        found += resource.getInputStream().readAllBytes().length;
                    }
                }
                case "all" -> {
                    for (IResource resource : manager.getAllResources(new ResourceLocation("minecraft",
                            "models/" + model + ".json"))) {
                        resource.close();
                        found++;
                    }
                }
                default ->
                        found += manager.has(new ResourceLocation("minecraft", "armatures/" + model + ".json")) ? 0 : 1;
            }
        }
        return found;
    }

}
