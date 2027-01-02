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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * One transformer exclusion check per class, sized like DJ2: 44 coremods, each excluding its own class and a package
 * or two, over 60k class names.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class ExclusionBenchmark {

    private static final int MODS = 300;
    private static final int CLASSES = 60_000;
    private static final int COREMODS = 44;

    @Param({ "scan", "prefixSet" }) public String check;

    private String[] names;
    private String[] prefixes;
    private PrefixSet set;

    @Setup
    public void setUp() {
        List<String> exclusions = new ArrayList<>(List.of("scala."));
        for (int i = 0; i < COREMODS; i++) {
            String mod = "com.mod" + i * 7 + ".";
            exclusions.add(mod + "core.CoreMod");
            exclusions.add(mod + "asm.");
            if (i % 3 == 0) {
                exclusions.add(mod + "mixin.");
            }
        }
        prefixes = exclusions.toArray(String[]::new);
        set = PrefixSet.of(exclusions);

        names = new String[CLASSES];
        for (int i = 0; i < CLASSES; i++) {
            String sub = switch (i % 5) {
                case 0 -> "asm.";
                case 1 -> "client.render.";
                case 2 -> "common.block.";
                case 3 -> "core.";
                default -> "util.";
            };
            names[i] = "com.mod" + i % MODS + "." + sub + "Thing" + i + (i % 10 == 0 ? "$1" : "");
        }
        // Fresh strings, as GameLoader hands over from replace('/', '.')
        for (int i = 0; i < CLASSES; i++) {
            names[i] = new String(names[i].toCharArray());
        }
    }

    @Benchmark
    public void check(Blackhole hole) {
        boolean scan = check.equals("scan");
        for (String name : names) {
            hole.consume(scan ? scan(name) : set.test(name));
        }
    }

    private boolean scan(String name) {
        for (String prefix : prefixes) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

}
