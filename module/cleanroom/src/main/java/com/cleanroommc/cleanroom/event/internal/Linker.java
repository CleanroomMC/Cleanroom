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

import com.cleanroommc.cleanroom.event.EventScope;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;

/**
 * The bootstrap behind {@code Events.post} sites that {@link PostLinker} rewrote. Each site posts one exact class
 * into {@link EventScope#GLOBAL}, so it binds that class's route or lane bus once.
 */
public final class Linker {

    // Beyond two dispatcher blocks HotSpot rarely inlines the whole chain
    // Keep the original constant bus target for sites that already have a long list when first linked
    private static final int MAX_LINKED_SLOTS = 32;
    private static final MethodHandle ROUTE_POST;
    private static final MethodHandle BUS_POST;
    private static final MethodHandle LINKED_POST;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            ROUTE_POST = lookup.findVirtual(Route.class, "post", MethodType.methodType(boolean.class, Object.class));
            BUS_POST = lookup.findVirtual(EventBus.class, "post", MethodType.methodType(boolean.class, Event.class));
            LINKED_POST = Index.get()
                    .trustedLookup()
                    .findVirtual(EventBus.class, "postLinked", MethodType.methodType(boolean.class, Class.class,
                                    Lane.class, Dispatcher.class, Event.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Linker() { }

    /**
     * Links {@code Events.post(E)} for its exact event class, keeping the call's descriptor.
     */
    public static CallSite post(MethodHandles.Lookup lookup, String name, MethodType type, Class<?> event) {
        MethodHandle post;
        if (Event.class.isAssignableFrom(event)) {
            EventBus bus = space().busFor(event);
            Lane lane = Dispatcher.ENABLED && bus.getClass() == EventBus.class
                    ? bus.linkedLane(event.asSubclass(Event.class))
                    : null;
            post = lane == null || lane.listeners().length > MAX_LINKED_SLOTS ? BUS_POST.bindTo(bus) : lane.link(bus);
        } else {
            post = ROUTE_POST.bindTo(space().route(event));
        }
        if (type.returnType() != boolean.class) {
            post = MethodHandles.foldArguments(MethodHandles.identity(Object.class), post.asType(MethodType.methodType(
                            void.class, Object.class)));
        }
        return new ConstantCallSite(post.asType(type));
    }

    private static Space space() {
        return EventScope.GLOBAL.space();
    }

    // All linked posts on a lane share a target
    // Binding the compiled dispatcher lets HotSpot inline through the listeners and eliminate the allocation when the event does not escape
    static final class ForgeSite extends MutableCallSite {

        private final MethodHandle post;

        ForgeSite(EventBus bus, Lane lane, @Nullable Dispatcher dispatcher) {
            this(LINKED_POST.bindTo(bus).bindTo(lane.route.type()).bindTo(lane), dispatcher);
        }

        private ForgeSite(MethodHandle post, @Nullable Dispatcher dispatcher) {
            super(post.bindTo(capped(dispatcher)));
            this.post = post;
        }

        // A lane that grew past the cap after linking posts through the bus, which still dispatches it directly
        private static @Nullable Dispatcher capped(@Nullable Dispatcher dispatcher) {
            return dispatcher == null || dispatcher.listeners.length > MAX_LINKED_SLOTS ? null : dispatcher;
        }

        void update(@Nullable Dispatcher dispatcher) {
            setTarget(post.bindTo(capped(dispatcher)));
            MutableCallSite.syncAll(new MutableCallSite[] { this });
        }

    }

}
