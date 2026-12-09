/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.strata.Veins;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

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
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * One kind's bake over a pack-sized label set, on the bake thread that a reload runs it on. Every label sits in one
 * of fifty folders and has a code layer of about eight elements. A fifth reference earlier labels, a tenth get a pack
 * layer that removes a reference and adds an element back, and one in fifty retains. One label per hundred gathers a
 * folder through a query, less what a difference of two labels holds.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class LabelBakeBenchmark {

    private static final Labelable<String> WORD = Labelable.of("bench:word", String.class, name -> name, word -> word)
            .build();

    @Benchmark
    public LabelIndex<String> bake(Labels labels) {
        return Veins.bake(WORD.vein(), labels.entries);
    }

    @State(Scope.Benchmark)
    public static class Labels {

        @Param({ "1000", "5000" }) public int labels;

        private List<Deposit<LabelEntry<String>>> entries;

        private static String name(int label) {
            return "bench:folder_" + label % 50 + "/label_" + label;
        }

        @Setup
        public void setUp() {
            Random random = new Random(1122);
            Stratum code = Stratum.code("code", false);
            Stratum pack = Stratum.code("pack", false);
            entries = new ArrayList<>();
            List<Deposit<LabelEntry<String>>> packs = new ArrayList<>();
            for (int i = 0; i < labels; i++) {
                Namespaced id = Identifier.parse(name(i));
                LabelEntry.Builder<String> entry = LabelEntry.builder(WORD);
                for (int j = 0; j < 8; j++) {
                    entry.add("element_" + random.nextInt(labels * 4));
                }
                if (i > 0 && random.nextInt(5) == 0) {
                    entry.include(WORD.label(name(random.nextInt(i))));
                }
                entries.add(new Deposit<>(id, code, entry.build()));
                if (random.nextInt(10) == 0) {
                    LabelEntry.Builder<String> edit = LabelEntry.builder(WORD)
                            .remove(WORD.label(name(random.nextInt(labels))))
                            .add("element_" + random.nextInt(labels * 4));
                    if (random.nextInt(5) == 0) {
                        edit.retain(WORD.label(name(random.nextInt(labels))));
                    }
                    packs.add(new Deposit<>(id, pack, edit.build()));
                }
            }
            entries.addAll(packs);
            for (int i = 0; i < labels / 100; i++) {
                LabelEntry<String> gathered = LabelEntry.builder(WORD)
                        .includeMatching("bench:folder_" + i % 50 + "/*")
                        .remove(WORD.label(name(random.nextInt(labels)))
                                        .minus(WORD.label(name(random.nextInt(labels)))))
                        .build();
                entries.add(new Deposit<>(new Identifier("bench", "gathered/" + i), code, gathered));
            }
        }

    }

}
