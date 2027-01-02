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

import zone.rong.imaginebreaker.Index;

import org.junit.jupiter.api.Test;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.Cancelable;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import net.minecraftforge.fml.common.eventhandler.ListenerList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LinkedForgePostTest {

    private static void warm(Lane lane, MethodHandle post) throws Throwable {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            post.invoke(new Child());
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Dispatcher failed to compile");
            }
        } while (lane.dispatcher == null);
    }

    @Test
    void linkedPostsKeepIdentityAcrossNestedPostsAndInheritedChanges() throws Throwable {
        EventBus bus = MinecraftForge.EVENT_BUS;
        int id = bus.space().base();
        ListenerList parent = new Parent().getListenerList();
        var seen = new ArrayList<Event>();
        MethodHandle post = Linker.post(Index.get().trustedLookup(), "post", MethodType.methodType(boolean.class,
                        Event.class),
                Child.class)
                .dynamicInvoker();
        Event outer = new Child();
        Event nested = new Child();
        IEventListener listener = event -> {
            if (event == outer) {
                seen.add(event);
                try {
                    assertThat((boolean) post.invokeExact(nested)).isTrue();
                } catch (Throwable t) {
                    throw new AssertionError(t);
                }
            } else if (event == nested) {
                seen.add(event);
                event.setCanceled(true);
            }
        };
        assertThat((boolean) post.invokeExact(outer)).isFalse();
        parent.register(id, EventPriority.NORMAL, listener);
        try {
            warm(bus.linkedLane(Child.class), post);
            var replacement = new Custom();
            assertThat((boolean) post.invokeExact((Event) replacement)).isFalse();
            assertThat(replacement.reads).isOne();
            assertThat((boolean) post.invokeExact(outer)).isFalse();
            assertThat(seen).containsExactly(outer, nested);
            assertThat(outer.getPhase()).isEqualTo(EventPriority.NORMAL);
            assertThat(outer.isCanceled()).isFalse();
        } finally {
            parent.unregister(id, listener);
        }
        assertThat((boolean) post.invokeExact(outer)).isFalse();
        assertThat((boolean) post.invokeExact(nested)).isTrue();
        assertThat(seen).hasSize(2);
    }

    @Test
    void failureExposesTheLiveArrayAndRetiresTheBoundDispatcher() throws Throwable {
        var failure = new IllegalStateException();
        Event failing = new Child();
        var bus = new EventBus((b, event, array, index, thrown) -> {
            assertThat(thrown).isSameAs(failure);
            assertThat(event).isSameAs(failing);
            assertThat(index).isEqualTo(1);
            array[index] = e -> e.setCanceled(true);
        });
        try {
            failing.getListenerList().register(bus.space().base(), EventPriority.HIGH, e -> {
                if (e == failing) {
                    throw failure;
                }
            });
            Lane lane = bus.linkedLane(Child.class);
            MethodHandle post = lane.link(bus);
            warm(lane, post);
            assertThatThrownBy(() -> post.invoke(failing)).isSameAs(failure);
            assertThat(lane.dispatcher()).isNull();
            assertThat((boolean) post.invokeExact((Event) new Child())).isTrue();
            bus.shutdown();
            assertThat((boolean) post.invokeExact((Event) new Child())).isFalse();
        } finally {
            bus.space().close();
        }
    }

    @Test
    void aPostThatEnteredAnOldTargetSeesTheReplacement() throws Throwable {
        var bus = new EventBus();
        try {
            int id = bus.space().base();
            var list = new Child().getListenerList();
            IEventListener cancel = event -> event.setCanceled(true);
            list.register(id, EventPriority.NORMAL, cancel);
            Lane lane = bus.linkedLane(Child.class);
            MethodHandle post = lane.link(bus);
            warm(lane, post);
            MethodHandle stale = new Linker.ForgeSite(bus, lane, lane.dispatcher).getTarget();
            Thread.ofPlatform().start(() -> {
                list.unregister(id, cancel);
                list.register(id, EventPriority.LOW, event -> event.setResult(Event.Result.ALLOW));
            }).join();

            for (var target : new MethodHandle[] { stale, post }) {
                Event next = new Child();
                assertThat((boolean) target.invokeExact(next)).isFalse();
                assertThat(next.getResult()).isEqualTo(Event.Result.ALLOW);
                assertThat(next.getPhase()).isEqualTo(EventPriority.LOW);
            }
        } finally {
            bus.space().close();
        }
    }

    public static class Parent extends Event { }

    @Cancelable
    public static class Child extends Parent { }

    public static class Custom extends Event {

        private static final ListenerList LIST = new ListenerList();

        int reads;

        @Override
        public ListenerList getListenerList() {
            reads++;
            return LIST;
        }

        @Override
        protected void setup() { }

    }

}
