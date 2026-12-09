/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.discovery;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndexes;
import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.Event.Subscribe;
import com.cleanroommc.cleanroom.event.internal.Route;
import com.cleanroommc.cleanroom.event.internal.Subscribers.Indexed;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.eventhandler.Cancelable;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.GenericEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;

import static com.cleanroommc.test.TestZips.bytes;
import static org.assertj.core.api.Assertions.assertThat;

class IndexedSubscribersTest {

    private static final List<String> CALLS = new ArrayList<>();

    private static List<String> post(EventBus bus) {
        CALLS.clear();
        bus.post(new Plain());
        bus.post(new Stoppable());
        bus.post(new Typed<>(String.class));
        bus.post(new Typed<>(Integer.class));
        return List.copyOf(CALLS);
    }

    private static ClassInfo info(Class<?> indexed) throws Exception {
        return CodeIndexes.info(bytes(indexed));
    }

    private static @Nullable List<Indexed> subscribers(Class<?> indexed, Class<?> target) throws Exception {
        return IndexedSubscribers.read(lookup(target), target, info(indexed));
    }

    private static List<String> postNative(List<com.cleanroommc.cleanroom.event.internal.Subscribers.Method> methods,
            EventBus bus) {
        Route.install(methods.stream()
                        .map(com.cleanroommc.cleanroom.event.internal.Subscribers.Method::entry)
                        .toList());
        return post(bus);
    }

    private static MethodHandles.Lookup lookup(Class<?> target) throws IllegalAccessException {
        return MethodHandles.privateLookupIn(target, MethodHandles.lookup());
    }

    @BeforeEach
    void setUp() {
        CALLS.clear();
    }

    @Test
    void indexedRegistrationMatchesReflective() throws Exception {
        List<String> expected = List.of("high", "package", "cancel", "canceled true", "strings", "raw", "raw");

        EventBus reflective = new EventBus();
        reflective.register(Subscribers.class);
        assertThat(post(reflective)).isEqualTo(expected);

        List<Indexed> subscribers = subscribers(Subscribers.class, Subscribers.class);
        assertThat(subscribers)
                .extracting(Indexed::name)
                .containsExactlyInAnyOrder("high", "packagePrivate", "canceled", "cancel", "skipped", "strings", "raw");
        EventBus indexed = new EventBus();
        indexed.registerIndexed(lookup(Subscribers.class), Subscribers.class, subscribers);
        assertThat(post(indexed)).isEqualTo(expected);
    }

    @Test
    void indexedNativeRegistrationMatchesReflective() throws Exception {
        List<String> expected = List.of("private", "veto", "canceled", "strings");
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "test";
        ModContainer owner = new DummyModContainer(metadata);
        MethodHandles.Lookup lookup = lookup(NativeSubscribers.class);

        EventBus reflective = new EventBus();
        assertThat(postNative(com.cleanroommc.cleanroom.event.internal.Subscribers.scan(reflective.space(), lookup,
                        NativeSubscribers.class, owner),
                reflective)).isEqualTo(expected);

        EventBus indexed = new EventBus();
        assertThat(postNative(com.cleanroommc.cleanroom.event.internal.Subscribers.indexed(indexed.space(), lookup,
                        NativeSubscribers.class, subscribers(NativeSubscribers.class, NativeSubscribers.class), owner),
                indexed)).isEqualTo(expected);
    }

    @Test
    void cleanroomModDiscoveryPicksStaticNativeSubscribersOnTheirSide() throws Exception {
        assertThat(IndexedSubscribers.staticSubscriber(info(Native.class))).isTrue();
        assertThat(IndexedSubscribers.staticSubscriber(info(InstanceNative.class))).isFalse();
        assertThat(IndexedSubscribers.loadsOn(info(ClientNative.class), Side.CLIENT)).isTrue();
        assertThat(IndexedSubscribers.loadsOn(info(ClientNative.class), Side.SERVER)).isFalse();
        assertThat(IndexedSubscribers.loadsOn(info(Native.class), Side.SERVER)).isTrue();
    }

    @Test
    void classesTheIndexCannotDescribeFallBack() throws Exception {
        assertThat(subscribers(Wildcard.class, Wildcard.class)).isNull();
        assertThat(subscribers(Parameterized.class, Parameterized.class)).isNull();

        // The index read Subscribers' methods, which a transformer such as @Optional.Method has since stripped
        assertThat(subscribers(Subscribers.class, Stripped.class)).isNull();
    }

    public static class Plain extends Event { }

    @Cancelable
    public static class Stoppable extends Event implements com.cleanroommc.cleanroom.event.Event.Cancellable { }

    public static class Typed<T> extends GenericEvent<T> {

        Typed(Class<T> type) {
            super(type);
        }

    }

    public static class Subscribers {

        @SubscribeEvent(priority = EventPriority.HIGH)
        public static void high(Plain event) {
            CALLS.add("high");
        }

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public static void cancel(Stoppable event) {
            event.setCanceled(true);
            CALLS.add("cancel");
        }

        @SubscribeEvent(priority = EventPriority.LOW, receiveCanceled = true)
        public static void canceled(Stoppable event) {
            CALLS.add("canceled " + event.isCanceled());
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public static void skipped(Stoppable event) {
            CALLS.add("skipped");
        }

        @SubscribeEvent
        public static void strings(Typed<String> event) {
            CALLS.add("strings");
        }

        @SubscribeEvent(priority = EventPriority.LOW)
        @SuppressWarnings("rawtypes")
        public static void raw(Typed event) {
            CALLS.add("raw");
        }

        @SubscribeEvent
        static void packagePrivate(Plain event) {
            CALLS.add("package");
        }

        @SubscribeEvent
        private static void hidden(Plain event) {
            CALLS.add("private");
        }

        @SubscribeEvent
        public void instance(Plain event) {
            CALLS.add("instance");
        }

    }

    public static class Wildcard {

        @SubscribeEvent
        public static void any(Typed<?> event) { }

    }

    public static class Parameterized {

        @SubscribeEvent
        public static void lists(Typed<List<String>> event) { }

    }

    public static class Native {

        @Subscribe
        public static void on(Plain event) { }

    }

    public static class NativeSubscribers {

        @Subscribe(priority = Priority.HIGH)
        public static boolean veto(Stoppable event) {
            CALLS.add("veto");
            return true;
        }

        @Subscribe
        public static void skipped(Stoppable event) {
            CALLS.add("skipped");
        }

        @Subscribe(priority = Priority.LOW, receiveCanceled = true, name = "late")
        public static void canceled(Stoppable event) {
            CALLS.add("canceled");
        }

        @Subscribe
        public static void strings(Typed<String> event) {
            CALLS.add("strings");
        }

        @Subscribe(priority = Priority.HIGH)
        private static void hidden(Plain event) {
            CALLS.add("private");
        }

    }

    public static class InstanceNative {

        @Subscribe
        public void on(Plain event) { }

    }

    @SideOnly(Side.CLIENT)
    public static class ClientNative {

        @Subscribe
        public static void on(Plain event) { }

    }

    public static class Stripped { }

}
