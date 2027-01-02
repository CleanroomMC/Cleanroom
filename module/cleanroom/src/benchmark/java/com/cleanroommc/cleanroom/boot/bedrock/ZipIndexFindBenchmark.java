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
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Lookups and small reads against one jar from many loading threads, which all pass the close guard.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class ZipIndexFindBenchmark {

    private static final int ENTRIES = 4096;

    private Path jar;
    private ZipIndex index;
    private String[] names;

    @Setup
    public void setup() throws IOException {
        jar = Files.createTempFile("zipindex", ".jar");
        names = new String[ENTRIES];
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (int i = 0; i < ENTRIES; i++) {
                names[i] = "com/example/mod/sub" + i % 64 + "/Thing" + i + ".class";
                out.putNextEntry(new ZipEntry(names[i]));
                out.write(new byte[64]);
                out.closeEntry();
            }
        }
        index = ZipIndex.open(jar);
    }

    @TearDown
    public void tearDown() throws IOException {
        index.close();
        Files.delete(jar);
    }

    @Benchmark
    @Threads(1)
    public long find1() {
        return index.find(names[ThreadLocalRandom.current().nextInt(ENTRIES)]);
    }

    @Benchmark
    @Threads(8)
    public long find8() {
        return index.find(names[ThreadLocalRandom.current().nextInt(ENTRIES)]);
    }

    @Benchmark
    @Threads(8)
    public byte[] read8() throws IOException {
        return index.read(names[ThreadLocalRandom.current().nextInt(ENTRIES)]);
    }

}
