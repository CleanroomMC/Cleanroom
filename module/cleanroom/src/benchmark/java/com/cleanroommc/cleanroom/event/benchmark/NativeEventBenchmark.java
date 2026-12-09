/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.benchmark;

import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.EventScope;
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.event.EventRules;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModMetadata;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class NativeEventBenchmark {

    private static final int REGISTRATION_BATCH = 16;

    private static EventSubscription.Group group() {
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "bench";
        metadata.name = "Bench";
        return new EventSubscription.Group(new DummyModContainer(metadata));
    }

    // "ordered" names every listener, so ranking runs on each compile and post costs show whether rules leak in
    private static void rules(String rules, Path dir) throws IOException {
        Path strata = Files.createDirectories(dir.resolve("strata"));
        Files.writeString(strata.resolve("events.json"),
                rules.equals("ordered")
                        ? """
                          {"order": {"%s": ["bench:%s", "bench"], "%s": ["bench:%s#1", "bench"]}}
                          """.formatted(Signal.class.getName(), Posts.class.getName(), Vetoed.class.getName(),
                                Vetoed.class.getName())
                        : "{}");
        EventRules.load(dir);
    }

    @Benchmark
    public int post(Posts state) {
        state.scope.post(new Signal(1));
        return state.sum[0];
    }

    @Benchmark
    public boolean gate(Posts state) {
        return state.scope.post(new Vetoed(1));
    }

    @Benchmark
    @BenchmarkMode(Mode.SingleShotTime)
    @OperationsPerInvocation(REGISTRATION_BATCH)
    public void registration(Registrations state) {
        for (int i = 0; i < REGISTRATION_BATCH; i++) {
            state.subscriptions.add(state.scope.on(Signal.class).in(state.group).listen(state::accept));
        }
    }

    public record Signal(int value) implements Event { }

    public record Vetoed(int value) implements Event.Cancellable { }

    @State(Scope.Thread)
    public static class Posts {

        private final int[] sum = { 0 };

        @Param({ "1", "4", "16" }) public int listeners;
        @Param({ "none", "ordered" }) public String rules;
        private EventScope scope;

        @Setup
        public void setup() throws IOException {
            rules(rules, Files.createTempDirectory("native-events"));
            scope = Events.scope();
            EventSubscription.Group group = group();
            for (int i = 0; i < listeners; i++) {
                scope.on(Signal.class).in(group).listen(this::accept);
                scope.gate(Vetoed.class).in(group).cancelIf(this::test);
            }
        }

        @TearDown
        public void close() {
            scope.close();
        }

        private void accept(Signal event) {
            sum[0] += event.value();
        }

        private boolean test(Vetoed event) {
            sum[0] += event.value();
            return false;
        }

    }

    @State(Scope.Thread)
    public static class Registrations {

        private final List<EventSubscription> subscriptions = new ArrayList<>();
        private final int[] sum = { 0 };

        @Param({ "none", "ordered" }) public String rules;
        private EventScope scope;
        private EventSubscription.Group group;

        @Setup
        public void setup() throws IOException {
            rules(rules, Files.createTempDirectory("native-events"));
            scope = Events.scope();
            group = group();
        }

        @TearDown(Level.Iteration)
        public void cleanup() {
            subscriptions.forEach(EventSubscription::close);
            subscriptions.clear();
        }

        private void accept(Signal event) {
            sum[0] += event.value();
        }

    }

}
