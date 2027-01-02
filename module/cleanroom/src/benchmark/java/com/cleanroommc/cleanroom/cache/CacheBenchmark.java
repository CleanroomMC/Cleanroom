/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.cache;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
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
import org.openjdk.jmh.annotations.Warmup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Cost of {@link CacheRequest#get} on an entry that is already cached, the path every launch takes.
 * An unchanged file stamp lets the cache skip hashing the content.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class CacheBenchmark {

    private Path root;
    private Cache cache;
    private byte[] content;

    @Setup
    public void setUp() throws IOException {
        root = Files.createTempDirectory("cache-benchmark");
        System.setProperty("cleanroom.cache.root.instance", root.toString());
        cache = Cache.instance(root).namespace("benchmark");
        content = new byte[64 * 1024];
        new Random(1).nextBytes(content);
        cache.fromBytes(content).get("entry");
    }

    @TearDown
    public void tearDown() throws IOException {
        MoreFiles.deleteRecursively(root, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    @Benchmark
    public Path cachedGet() throws IOException {
        return cache.fromBytes(() -> content).get("entry");
    }

}
