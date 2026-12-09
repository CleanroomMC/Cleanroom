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
import org.openjdk.jmh.infra.Blackhole;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Reading the stored class cache at launch and looking up every class in it, sized like a large pack with 516k runs
 * over 4 segments. {@code decoded} reads the entries into a map of objects, {@code packed} uses the int tables over the
 * file.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(value = 1, jvmArgs = "-Xmx4g")
public class ClassCacheBenchmark {

    private static final int ENTRIES = 516_000;
    private static final String[] SEGMENTS = { "a1b2c3", "d4e5f6", "0718293a", "4b5c6d7e" };

    @Param({ "packed", "decoded" }) public String form;

    private ByteBuffer file;
    private ClassCache.Key[] keys;
    private ClassCache.Stamp[] stamps;
    private ClassCache.Pack pack;
    private Map<ClassCache.Key, ClassCache.Entry> decoded;

    @Setup
    public void setUp() {
        Map<ClassCache.Key, ClassCache.Entry> entries = new HashMap<>();
        keys = new ClassCache.Key[ENTRIES];
        stamps = new ClassCache.Stamp[ENTRIES];
        for (int i = 0; i < ENTRIES; i++) {
            String name = "com.mod" + i % 1150 + ".content.block.Block" + i / 1150 + (i % 7 == 0 ? "$Inner" : "");
            keys[i] = new ClassCache.Key(name, SEGMENTS[i % SEGMENTS.length]);
            ByteBuffer output = i % 3 == 0 ? null : ByteBuffer.wrap(new byte[64 + i % 512]);
            List<String> mixins = i % 11 == 0 ? List.of("mixins.mod.json:BlockMixin") : List.of();
            stamps[i] = new ClassCache.Stamp(i, i * 31, i * 17);
            entries.put(keys[i], new ClassCache.Entry(stamps[i], mixins, output));
        }
        file = ByteBuffer.wrap(ClassCache.serialize("benchmark", 1, entries));
        pack = ClassCache.Pack.of(file.duplicate(), null);
        decoded = pack.entries();
    }

    @Benchmark
    public Object read() {
        ClassCache.Pack read = ClassCache.Pack.of(file.duplicate(), null);
        return form.equals("packed") ? read : read.entries();
    }

    @Benchmark
    public void find(Blackhole hole) {
        if (form.equals("packed")) {
            for (int i = 0; i < keys.length; i++) {
                int row = pack.row(keys[i]);
                hole.consume(row >= 0 ? pack.entry(row, stamps[i]) : null);
            }
        } else {
            for (int i = 0; i < keys.length; i++) {
                ClassCache.Entry entry = decoded.get(keys[i]);
                hole.consume(entry != null && entry.input().equals(stamps[i]) ? entry : null);
            }
        }
    }

}
