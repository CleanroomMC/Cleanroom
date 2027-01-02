/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.sync;

import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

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

import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Encodes and decodes a keyed category.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class SyncEnvelopeBenchmark {

    @Param({ "100", "5000" }) public int entries;

    private SyncSchema<Obj2ObjOrderedMap<Namespaced, String>> schema;
    private Obj2ObjOrderedMap<Namespaced, String> values;
    private byte[] encoded;

    @Setup
    public void setup() {
        Random random = new Random(0);
        values = Obj2ObjMap.linked();
        for (int i = 0; i < entries; i++) {
            StringBuilder value = new StringBuilder();
            for (int length = 64 + random.nextInt(512); length > 0; length--) {
                value.append((char) (' ' + random.nextInt(95)));
            }
            values.put(new Identifier("mod" + i % 40, "recipes/item_" + i), value.toString());
        }
        schema = SyncSchema.version(1, Marshals.TEXT).keyed(map -> map, map -> map);
        encoded = schema.encode(values);
    }

    @Benchmark
    public byte[] encode() {
        return schema.encode(values);
    }

    @Benchmark
    public Obj2ObjOrderedMap<Namespaced, String> decode() {
        return schema.decode(encoded);
    }

}
