/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock;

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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * A launch's first pass over every {@code org.lwjgl} class on the classpath, once per fork so the JIT is cold as at
 * boot. {@code merge} loads LWJGLY and runs it on each class, {@code cached} opens the file an earlier launch saved
 * and answers each class from it. Run on 1, 2 and 4 cores with {@code taskset}.
 */
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 0)
@Measurement(iterations = 1)
@Fork(10)
public class LwjglyCacheBenchmark {

    private static final String LWJGLY = "com.cleanroommc.lwjgly.LWJGLYTransformer";

    private static Map<String, byte[]> classes() throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (!entry.contains("lwjgl-") || entry.contains("natives") || !entry.endsWith(".jar")) {
                continue;
            }
            try (JarFile jar = new JarFile(entry)) {
                for (JarEntry each : Collections.list(jar.entries())) {
                    String name = each.getName();
                    if (name.startsWith("org/lwjgl/") && name.endsWith(".class")) {
                        try (InputStream in = jar.getInputStream(each)) {
                            out.put(name.substring(0, name.length() - ".class".length()), in.readAllBytes());
                        }
                    }
                }
            }
        }
        return out;
    }

    private static MethodHandle transform() throws ReflectiveOperationException {
        return MethodHandles.publicLookup()
                .findStatic(Class.forName(LWJGLY), "transform", MethodType.methodType(byte[].class, String.class,
                                byte[].class));
    }

    @Benchmark
    public void merge(Inputs inputs, Blackhole hole) throws Throwable {
        MethodHandle transform = transform();
        for (Map.Entry<String, byte[]> each : inputs.classes.entrySet()) {
            hole.consume((byte[]) transform.invokeExact(each.getKey(), each.getValue()));
        }
    }

    @Benchmark
    public void cached(Saved saved, Blackhole hole) {
        LwjglyCache cache = LwjglyCache.open(saved.directory, "bench");
        for (Map.Entry<String, byte[]> each : saved.classes.entrySet()) {
            hole.consume(cache.get(each.getKey(), each.getValue()));
        }
    }

    @State(Scope.Benchmark)
    public static class Inputs {

        Map<String, byte[]> classes;

        @Setup
        public void setup() throws IOException {
            classes = classes();
        }

    }

    /**
     * Merges in setup to write the file, which the measured fork then reads cold.
     */
    @State(Scope.Benchmark)
    public static class Saved {

        Map<String, byte[]> classes;
        Path directory;

        @Setup
        public void setup() throws Throwable {
            classes = classes();
            directory = Files.createTempDirectory("lwjgly-cache");
            LwjglyCache cache = LwjglyCache.open(directory, "bench");
            MethodHandle transform = transform();
            for (Map.Entry<String, byte[]> each : classes.entrySet()) {
                cache.put(each.getKey(), each.getValue(), (byte[]) transform.invokeExact(each.getKey(),
                                each.getValue()));
            }
            cache.save();
        }

    }

}
