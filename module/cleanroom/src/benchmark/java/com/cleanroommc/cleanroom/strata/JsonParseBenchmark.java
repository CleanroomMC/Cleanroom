/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * {@link JsonDialect#parse} against a stream reader over the same bytes, for recipe-shaped documents. These take the
 * byte parser and never reach the Gson fallback. Run with {@code -prof gc} for allocation.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class JsonParseBenchmark {

    private static final TypeAdapter<JsonElement> ADAPTER = new Gson().getAdapter(JsonElement.class);

    @Param({ "120", "600", "3000", "20000" }) public int size;
    @Param({ "false", "true" }) public boolean unicode;

    private byte[] document;

    @Setup
    public void setup() {
        StringBuilder json = new StringBuilder("{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"ABA\",\"BCB\",\"ABA\"],\"key\":{");
        for (int i = 0; json.length() < size; i++) {
            json.append(i == 0 ? "" : ",")
                    .append("\"k")
                    .append(i)
                    .append("\":{\"item\":\"modid:item_")
                    .append(i)
                    .append(unicode ? "_é中" : "")
                    .append("\",\"data\":")
                    .append(i % 16)
                    .append('}');
        }
        document = json.append("},\"result\":{\"item\":\"minecraft:stone\",\"count\":1}}")
                .toString()
                .getBytes(StandardCharsets.UTF_8);
    }

    @Benchmark
    public JsonElement dialect() throws IOException {
        return JsonDialect.parse(document);
    }

    @Benchmark
    public JsonElement stream() throws IOException {
        JsonReader reader = new JsonReader(new InputStreamReader(new ByteArrayInputStream(document),
                StandardCharsets.UTF_8));
        reader.setStrictness(Strictness.LEGACY_STRICT);
        return ADAPTER.read(reader);
    }

}
