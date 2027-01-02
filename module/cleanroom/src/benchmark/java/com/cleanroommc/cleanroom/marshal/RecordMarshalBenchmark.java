/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.marshal;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.About;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Art;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Code;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Compatibility;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Entrypoints;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Kind;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Network;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Person;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relations;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Tamper;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Derived record marshals end to end, on a {@link ModDescriptor} and on a record of primitives such as a sync payload.
 */
@State(Scope.Benchmark)
public class RecordMarshalBenchmark {

    private static final ModDescriptor DESCRIPTOR = sample();
    private static final Sample SAMPLE = new Sample(12, -3, 7_000_000_000L, 0.5F, 2.25, true, (short) 9, 'c', (byte) 1,
            40);

    private static ModDescriptor sample() {
        Map<String, String> links = new LinkedHashMap<>();
        links.put("homepage", "https://example.com");
        links.put("issues", "https://example.com/issues");
        About about = new About("A mod.", "A longer description.", "MIT", List.of(new Person("Rongmario", null, null),
                        new Person("Someone", "Artist", "https://example.com/someone")),
                List.of(new Person("Helper", null, null)), null, links, new Art("icon.png", null, null, null, List.of(
                                "a.png", "b.png")),
                null);
        Relations relations = new Relations(List.of(new Dependency(Relation.REQUIRES, "jei", "[4.16,)", null, null,
                                EnabledSide.BOTH, Order.AFTER),
                        new Dependency(Relation.OPTIONAL, "crafttweaker", "*", null, null, EnabledSide.BOTH,
                                Order.AFTER),
                        new Dependency(Relation.CONFLICTS, "optifine", "*", "Replaces the renderer.", null,
                                EnabledSide.CLIENT, Order.NONE)),
                List.of(), List.of("forge"), List.of("example_api"));
        return new ModDescriptor(false, "example", "1.0.0", "Example", Kind.MOD, EnabledSide.BOTH,
                ModDescriptor.DEFAULT_JAVA_VERSION, about, relations, new Compatibility(Network.FORGE, "1.0.0", null),
                new Code(List.of("mixins.example.json"), List.of(), new Entrypoints("com/example/Mod", null, null,
                                null),
                        PrimerOrder.DEFAULT),
                List.of("config/example.cfg"), false, Tamper.NONE, "{}");
    }

    private static <T> T roundTrip(Marshal<T> marshal, T value) {
        return marshal.fromBytes(marshal.toBytes(value));
    }

    @Benchmark
    @BenchmarkMode(Mode.SingleShotTime)
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    @Warmup(iterations = 0)
    @Measurement(iterations = 1)
    @Fork(20)
    public Object cold() {
        return roundTrip(Marshal.record(ModDescriptor.class), DESCRIPTOR);
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    @Warmup(iterations = 3, time = 1)
    @Measurement(iterations = 5, time = 1)
    @Fork(2)
    public Object descriptor(Warm warm) {
        return roundTrip(warm.descriptors, DESCRIPTOR);
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    @Warmup(iterations = 3, time = 1)
    @Measurement(iterations = 5, time = 1)
    @Fork(2)
    public Object primitives(Warm warm) {
        return roundTrip(warm.samples, SAMPLE);
    }

    @State(Scope.Benchmark)
    public static class Warm {

        private final Marshal<ModDescriptor> descriptors = Marshal.record(ModDescriptor.class);
        private final Marshal<Sample> samples = Marshal.record(Sample.class);

    }

    public record Sample(int x,
            int y,
            long time,
            float scale,
            double weight,
            boolean on,
            short s,
            char c,
            byte b,
            int count) { }

}
