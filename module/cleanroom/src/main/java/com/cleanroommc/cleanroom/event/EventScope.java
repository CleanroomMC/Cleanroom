/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event;

import com.cleanroommc.cleanroom.event.internal.Space;

import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.IGenericEvent;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Objects;

/**
 * A routing namespace that posts events and registers listeners. Listeners in one scope never hear posts made in
 * another, and {@link #GLOBAL} is where the game posts. {@link Events#scope()} creates a private scope.
 */
public final class EventScope {

    public static final EventScope GLOBAL = new EventScope();

    private final Space space = new EventBus().space();

    EventScope() { }

    private static Class<?> checked(Class<?> type) {
        if (!Event.class.isAssignableFrom(Objects.requireNonNull(type, "type"))) {
            throw new IllegalArgumentException(type.getName() + " is not an Event");
        }
        return Space.listenable(type);
    }

    private static Class<?> generic(Class<?> type) {
        if (!IGenericEvent.class.isAssignableFrom(Objects.requireNonNull(type, "type"))) {
            throw new IllegalArgumentException(type.getName() + " is not a generic event");
        }
        return checked(type);
    }

    public <E extends Event> EventChannel<E> on(Class<E> type) {
        return new EventChannel<>(space, checked(type), null);
    }

    /**
     * Listens only to posts of a generic Forge event whose generic type is {@code generic}, compared by identity.
     *
     * @throws IllegalArgumentException when {@code type} is not a generic Forge event
     */
    public <E extends Event> EventChannel<E> on(Class<E> type, Type generic) {
        return new EventChannel<>(space, generic(type), Objects.requireNonNull(generic, "generic"));
    }

    public <E extends Event.Cancellable> EventChannel.Gate<E> gate(Class<E> type) {
        return new EventChannel.Gate<>(space, checked(type), null);
    }

    /**
     * Gates only posts of a generic Forge event whose generic type is {@code generic}, compared by identity.
     *
     * @throws IllegalArgumentException when {@code type} is not a generic Forge event
     */
    public <E extends Event.Cancellable> EventChannel.Gate<E> gate(Class<E> type, Type generic) {
        return new EventChannel.Gate<>(space, generic(type), Objects.requireNonNull(generic, "generic"));
    }

    /**
     * Java selects this overload for an argument declared as Event, even if the instance is cancellable.
     *
     * @return {@code event}
     */
    public <E extends Event> E post(E event) {
        dispatch(event);
        return event;
    }

    /**
     * @return whether a listener vetoed the post
     */
    public boolean post(Event.Cancellable event) {
        return dispatch(event);
    }

    /**
     * {@link EventSubscription.Group#register} on the default group of the mod registering now.
     */
    public List<EventSubscription> register(MethodHandles.Lookup lookup, Object target) {
        return EventSubscription.Group.current().register(this, lookup, target);
    }

    /**
     * Drops every listener of this scope for good and closes their subscriptions. Later posts reach nobody and later
     * registrations fail.
     *
     * @throws UnsupportedOperationException on {@link #GLOBAL}
     */
    public void close() {
        if (this == GLOBAL) {
            throw new UnsupportedOperationException("The global scope cannot be closed");
        }
        space.close().forEach(EventSubscription::close);
    }

    public boolean isClosed() {
        return space.isClosed();
    }

    public Space space() {
        return space;
    }

    private boolean dispatch(Event event) {
        if (event instanceof net.minecraftforge.fml.common.eventhandler.Event forge) {
            EventBus bus = space.busFor(forge.getClass());
            return bus != null && bus.post(forge);
        }
        return space.route(event.getClass()).post(event);
    }

}
