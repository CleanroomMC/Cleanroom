/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.fml.common.eventhandler;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * What a listener costs to bind and to call: an LMF class spun at once, a direct method handle, and the factory's
 * listener, which spins its LMF class once it gets hot. A large pack binds about 4,300 listeners, and most of them are
 * for events that fire once, such as registry events.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class ListenerFactoryBenchmark {

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final MethodType EVENT_CALLBACK = MethodType.methodType(void.class, Event.class);
    private static final int LISTENERS = 8;
    private static final MethodHandle[] HANDLES = new MethodHandle[LISTENERS];

    static int sink;

    static {
        try {
            for (int i = 0; i < LISTENERS; i++) {
                HANDLES[i] = LOOKUP.findStatic(
                    ListenerFactoryBenchmark.class, "on" + i, MethodType.methodType(void.class, Ping.class)
                );
            }
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * {@code eager} spins an LMF class per listener, {@code handle} wraps the method handle, {@code factory} is
     * {@link EventListenerFactory#createStaticListener}.
     */
    @Param({"eager", "handle", "factory"}) public String kind;

    private final Ping ping = new Ping();

    private Consumer<Event>[] bound;
    private int next;

    @Setup
    @SuppressWarnings("unchecked")
    public void bind() {
        this.bound = new Consumer[LISTENERS];
        for (int i = 0; i < LISTENERS; i++) {
            this.bound[i] = bind(HANDLES[i]);
        }
    }

    @SuppressWarnings("unchecked")
    private Consumer<Event> bind(MethodHandle handle) {
        switch (this.kind) {
            case "eager" -> {
                try {
                    MethodType signature = handle.type().changeReturnType(void.class);
                    return (Consumer<Event>) LambdaMetafactory.metafactory(
                        LOOKUP, "accept", MethodType.methodType(Consumer.class),
                        MethodType.methodType(void.class, Object.class), handle, signature
                    ).getTarget().invokeExact();
                } catch (Throwable failure) {
                    throw new IllegalStateException(failure);
                }
            }
            case "handle" -> {
                MethodHandle callback = handle.asType(EVENT_CALLBACK);
                return event -> {
                    try {
                        callback.invokeExact(event);
                    } catch (Throwable failure) {
                        throw new RuntimeException(failure);
                    }
                };
            }
            default -> {
                return EventListenerFactory.createStaticListener(LOOKUP, handle);
            }
        }
    }

    @Benchmark
    public Consumer<Event> bindOnly() {
        int i = this.next;
        this.next = (i + 1) % LISTENERS;
        return bind(HANDLES[i]);
    }

    @Benchmark
    public int bindAndCallOnce() {
        int i = this.next;
        this.next = (i + 1) % LISTENERS;
        bind(HANDLES[i]).accept(this.ping);
        return sink;
    }

    @Benchmark
    @OperationsPerInvocation(LISTENERS)
    public int call() {
        for (Consumer<Event> consumer : this.bound) {
            consumer.accept(this.ping);
        }
        return sink;
    }

    public static final class Ping extends Event { }

    static void on0(Ping ping) { sink += 1; }

    static void on1(Ping ping) { sink += 2; }

    static void on2(Ping ping) { sink += 3; }

    static void on3(Ping ping) { sink += 4; }

    static void on4(Ping ping) { sink += 5; }

    static void on5(Ping ping) { sink += 6; }

    static void on6(Ping ping) { sink += 7; }

    static void on7(Ping ping) { sink += 8; }

}
