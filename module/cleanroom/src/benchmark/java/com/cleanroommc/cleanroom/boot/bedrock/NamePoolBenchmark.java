/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Looks up 22,961 asset-like names and as many missing ones. {@code search} is {@code indexOf}, a {@code lowerBound}
 * followed by comparing the decoded name, or a {@code JarFile} entry lookup.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class NamePoolBenchmark {

    private static final int NAMES = 22_961;

    @Param({ "indexOf", "lowerBound", "jar" }) public String search;

    private NamePool pool;
    private List<String> lookups;
    private JarFile jar;

    @Setup
    public void setUp() throws IOException {
        TreeSet<String> names = new TreeSet<>();
        List<String> misses = new ArrayList<>();
        for (int i = 0; names.size() < NAMES; i++) {
            String mod = "mod" + i % 88;
            String kind = switch (i % 4) {
                case 0 -> "textures/blocks/";
                case 1 -> "textures/items/";
                case 2 -> "models/block/";
                default -> "blockstates/";
            };
            names.add("assets/" + mod + "/" + kind + "thing_" + i + (i % 4 < 2 ? ".png" : ".json"));
            misses.add("assets/" + mod + "/" + kind + "thing_" + i + ".png.mcmeta");
        }
        pool = NamePool.of(names);
        Path file = Files.createTempFile("names", ".jar");
        file.toFile().deleteOnExit();
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.closeEntry();
            }
        }
        jar = new JarFile(file.toFile(), true, ZipFile.OPEN_READ, Runtime.version());
        lookups = new ArrayList<>(names);
        lookups.addAll(misses);
    }

    @Benchmark
    public int lookup() {
        int found = 0;
        boolean indexOf = search.equals("indexOf");
        boolean inJar = search.equals("jar");
        for (String looked : lookups) {
            // A lookup's name is built fresh, so its hash is not cached yet
            String name = new String(looked);
            if (inJar) {
                found += jar.getJarEntry(name) != null ? 1 : 0;
            } else if (indexOf) {
                found += pool.indexOf(name) >= 0 ? 1 : 0;
            } else {
                int at = pool.lowerBound(name);
                found += at < pool.size() && pool.get(at).equals(name) ? 1 : 0;
            }
        }
        return found;
    }

}
