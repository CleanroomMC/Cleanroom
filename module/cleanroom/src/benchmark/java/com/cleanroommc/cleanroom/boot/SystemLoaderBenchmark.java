/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Wall time of a whole boot in a child JVM, up to the client's missing access token,
 * with and without the library loader as the system class loader.
 * A custom system class loader can turn off part of the JDK's class data sharing, and this measures what that costs.
 * Every launch shares one game directory, so the scan is warm after the setup's launch.
 * {@code cores} caps the child with {@code -XX:ActiveProcessorCount}, and 0 leaves it alone.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3)
@Measurement(iterations = 20)
@Fork(1)
public class SystemLoaderBenchmark {

    @Param({ "false", "true" }) public boolean systemLoader;
    @Param({ "0", "2" }) public int cores;

    private Path gameDir;
    private List<String> command;

    @Setup
    public void setUp() throws IOException, InterruptedException {
        gameDir = Files.createTempDirectory("system-loader-benchmark");
        command = new ArrayList<>();
        command.add(ProcessHandle.current().info().command().orElse("java"));
        if (systemLoader) {
            command.add("-Djava.system.class.loader=com.cleanroommc.cleanroom.bedrock.LibraryLoader");
        }
        if (cores > 0) {
            command.add("-XX:ActiveProcessorCount=" + cores);
        }
        command.addAll(List.of("-Dlog4j.configurationFile=log4j2.xml", "-cp", System.getProperty("java.class.path"),
                "com.cleanroommc.cleanroom.boot.Main", "--gameDir", gameDir.toString()));
        Path log = gameDir.resolve("child.log");
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start().waitFor();
        String output = Files.readString(log);
        if (!output.contains("Missing required option(s) [accessToken]")) {
            throw new IllegalStateException("The boot never reached the game's main class:\n" + output);
        }
    }

    @TearDown
    public void tearDown() throws IOException {
        MoreFiles.deleteRecursively(gameDir, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    @Benchmark
    public int boot() throws IOException, InterruptedException {
        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
                .waitFor();
    }

}
