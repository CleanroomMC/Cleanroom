/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.internal;

import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Event.Cancellable;
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayList;
import java.util.List;

import static com.cleanroommc.test.TestZips.bytes;
import static org.assertj.core.api.Assertions.assertThat;

public class PostLinkerTest {

    private static final String SITES = Sites.class.getName().replace('.', '/');

    private static byte[] original;
    private static byte[] linked;

    @BeforeAll
    static void link() throws IOException {
        original = bytes(Sites.class);
        linked = new PostLinker().link(original);
    }

    private static Object invoke(Class<?> sites, String name, int value) throws ReflectiveOperationException {
        return sites.getMethod(name, int.class).invoke(null, value);
    }

    private static List<String> calls(String name) {
        ClassModel model = ClassFile.of().parse(linked);
        MethodModel method = model.methods()
                .stream()
                .filter(each -> each.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
        List<String> calls = new ArrayList<>();
        method.code().orElseThrow().forEach(element -> {
            if (element instanceof InvokeDynamicInstruction indy) {
                calls.add(indy.name().stringValue());
            } else if (element instanceof InvokeInstruction call && call.owner().asInternalName().endsWith("/Events")) {
                calls.add("Events." + call.name().stringValue());
            }
        });
        return calls;
    }

    @Test
    void rewritesNewAndSingleStoreLocalsButNotParameters() {
        assertThat(calls("direct")).containsExactly("post");
        assertThat(calls("local")).containsExactly("post");
        assertThat(calls("impure")).containsExactly("post");
        assertThat(calls("parameter")).containsExactly("Events.post");
        assertThat(calls("reused")).containsExactly("Events.post");
        assertThat(calls("gate")).containsExactly("post");
        assertThat(calls("usedGate")).containsExactly("post");
    }

    @Test
    void linkedSitesPreserveConstructionAndDelivery() throws ReflectiveOperationException {
        Class<?> sites = new ClassLoader(PostLinkerTest.class.getClassLoader()) {

            {
                defineClass(Sites.class.getName(), linked, 0, linked.length);
            }

        }.loadClass(Sites.class.getName());
        assertThat(sites).isNotSameAs(Sites.class);

        invoke(sites, "initialize", 0);
        assertThat(Noisy.initialized).isTrue();
        assertThat(invoke(sites, "mutate", 42)).isEqualTo(42);

        Noisy.built = 0;
        assertThat(invoke(sites, "gate", 1)).isEqualTo(false);
        invoke(sites, "direct", 1);
        invoke(sites, "impure", 1);
        assertThat(Noisy.built).isEqualTo(1);

        List<Object> heard = new ArrayList<>();
        EventSubscription pings = Events.on(Ping.class).listen(heard::add);
        EventSubscription stops = Events.gate(Stop.class).cancelIf(stop -> stop.code() == 2);
        try {
            invoke(sites, "direct", 1);
            invoke(sites, "local", 2);
            assertThat(invoke(sites, "gate", 2)).isEqualTo(true);
            assertThat(invoke(sites, "gate", 3)).isEqualTo(false);
        } finally {
            stops.close();
            pings.close();
        }
        assertThat(heard).containsExactly(new Ping(1), new Ping(2));
    }

    public record Ping(int value) implements Event { }

    public record Stop(int code) implements Cancellable { }

    public static final class Noisy implements Event {

        public static boolean initialized;
        public static int built;

        public Noisy(int value) {
            built += value;
        }

    }

    public static final class Initialized implements Event {

        static {
            Noisy.initialized = true;
        }

    }

    public static final class Box implements Event {

        public int value;

        public Box() { }

        public Box(Box other, int value) {
            other.value = value;
        }

    }

    @SuppressWarnings("unused")
    public static final class Sites {

        public static void initialize(int value) {
            Events.post(new Initialized());
        }

        public static int mutate(int value) {
            Box other = new Box();
            Events.post(new Box(other, value));
            return other.value;
        }

        public static void direct(int value) {
            Events.post(new Ping(value));
        }

        public static Ping local(int value) {
            Ping ping = new Ping(value);
            Events.post(ping);
            return ping;
        }

        public static void impure(int value) {
            Events.post(new Noisy(value));
        }

        public static void parameter(Ping ping) {
            Events.post(ping);
        }

        public static void reused(int value) {
            Ping ping = new Ping(value);
            if (value > 1) {
                ping = new Ping(value - 1);
            }
            Events.post(ping);
        }

        public static boolean gate(int code) {
            return Events.post(new Stop(code));
        }

        public static Stop usedGate(int code) {
            return Events.post((Event) new Stop(code)) instanceof Stop stop ? stop : null;
        }

    }

}
