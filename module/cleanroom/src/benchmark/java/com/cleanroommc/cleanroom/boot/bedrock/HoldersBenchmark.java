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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/**
 * Finding the source of every class in a large pack, 258k classes over 1236 sources. {@code holders} uses the int
 * tables over each source's pool, {@code map} a {@code HashMap} by class name.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class HoldersBenchmark {

    private static final int SOURCES = 1236;
    private static final int CLASSES = 258_000;

    @Param({ "holders", "map" }) public String form;

    private SourceIndex.Holders holders;
    private Map<String, Integer> map;
    private List<String> lookups;

    @Setup
    public void setUp() {
        List<TreeSet<String>> names = new ArrayList<>();
        for (int i = 0; i < SOURCES; i++) {
            names.add(new TreeSet<>());
        }
        lookups = new ArrayList<>(CLASSES);
        for (int i = 0; i < CLASSES; i++) {
            int source = i % SOURCES;
            String name = "com/mod" + source + "/content/" + (i % 5 == 0 ? "block" : "item") + "/Thing" + i / SOURCES
                    + (i % 7 == 0 ? "$Inner" : "");
            names.get(source).add(name);
            lookups.add(name);
        }
        List<NamePool> pools = names.stream().map(NamePool::of).toList();
        holders = new SourceIndex.Holders(pools);
        map = new HashMap<>();
        for (int source = 0; source < SOURCES; source++) {
            NamePool pool = pools.get(source);
            for (int id = 0; id < pool.size(); id++) {
                holders.putIfAbsent(pool.get(id), source, id);
                map.putIfAbsent(pool.get(id), source);
            }
        }
    }

    @Benchmark
    public int find() {
        int found = 0;
        boolean table = form.equals("holders");
        for (String looked : lookups) {
            // A class loader builds each name fresh, so its hash is not cached yet
            String name = new String(looked);
            found += table ? holders.get(name) : map.getOrDefault(name, -1);
        }
        return found;
    }

}
