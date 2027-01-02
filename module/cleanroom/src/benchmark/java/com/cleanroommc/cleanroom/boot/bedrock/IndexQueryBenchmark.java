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

import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Searches of a frozen {@link SourceIndex}. Pass {@code -p pack=<instance dir>} for a real instance's {@code mods/},
 * with {@code annotation}, {@code type} and {@code referenced} naming what to look for in it. Otherwise
 * {@link BedrockBenchmark}'s generated pack stands in.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class IndexQueryBenchmark {

    @Param({ "" }) public String pack;
    @Param({ "com.example.Marker" }) public String annotation;
    @Param({ "java.lang.Runnable" }) public String type;
    @Param({ "java.lang.String" }) public String referenced;

    private Path gameDir;
    private SourceIndex index;

    @Setup
    public void setUp() throws IOException {
        System.setProperty("cleanroom.bedrock.cache", "false");
        gameDir = pack.isEmpty() ? Files.createTempDirectory("index-query-benchmark") : Path.of(pack);
        if (pack.isEmpty()) {
            BedrockBenchmark.main(new String[] { gameDir.toString(), "0" });
        }
        index = Bedrock.scan(LaunchContext.parse("--gameDir", gameDir.toString()), List.of(), ScalaProvider::provide);
    }

    @TearDown
    public void tearDown() throws IOException {
        if (pack.isEmpty()) {
            MoreFiles.deleteRecursively(gameDir, RecursiveDeleteOption.ALLOW_INSECURE);
        }
    }

    @Benchmark
    public long annotated() {
        return index.annotated(annotation).stream().count();
    }

    @Benchmark
    public long subtypes() {
        return index.classes().subtypesOf(type).stream().count();
    }

    /**
     * What the classes use stays in memory between calls.
     */
    @Benchmark
    public long referencing() {
        return index.classes().referencing(referenced).stream().count();
    }

    /**
     * The first search by use, which reads the largest source again.
     */
    @Benchmark
    @BenchmarkMode(Mode.SingleShotTime)
    @Warmup(iterations = 5)
    @Measurement(iterations = 10)
    public CodeIndex readUses() throws IOException {
        SourceScan largest = index.sources().getFirst();
        for (SourceScan scan : index.sources()) {
            if (scan.classes().size() > largest.classes().size()) {
                largest = scan;
            }
        }
        try (Content.Opened content = new Content.Opened(largest, null)) {
            return CodeIndex.read(content, IndexPart.USES, List.of());
        }
    }

}
