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

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Type;
import java.util.List;

/**
 * Posts events and registers listeners in {@link EventScope#GLOBAL}. Use {@link #scope()} for private events
 * and {@link EventHooks} to observe listeners across scopes.
 *
 * <pre>{@code
 * Events.on(Tick.class).listen(this::update);
 * Events.post(new Tick(number));
 *
 * EventChannel.Gate<PlayerJoinEvent> join = Events.gate(PlayerJoinEvent.class);
 * join.at(Event.Priority.HIGH).cancelIf(e -> banned.contains(e.player.getUniqueID()));
 * if (Events.post(new PlayerJoinEvent(player))) return;
 * }</pre>
 */
public final class Events {

    private Events() { }

    /**
     * Creates an independent scope. Close it to remove its listeners and prevent further registrations.
     */
    public static EventScope scope() {
        return new EventScope();
    }

    public static <E extends Event> EventChannel<E> on(Class<E> type) {
        return EventScope.GLOBAL.on(type);
    }

    /**
     * Listens only to posts of a generic Forge event whose generic type is {@code generic}, compared by identity.
     *
     * @throws IllegalArgumentException when {@code type} is not a generic Forge event
     */
    public static <E extends Event> EventChannel<E> on(Class<E> type, Type generic) {
        return EventScope.GLOBAL.on(type, generic);
    }

    public static <E extends Event.Cancellable> EventChannel.Gate<E> gate(Class<E> type) {
        return EventScope.GLOBAL.gate(type);
    }

    /**
     * Gates only posts of a generic Forge event whose generic type is {@code generic}, compared by identity.
     *
     * @throws IllegalArgumentException when {@code type} is not a generic Forge event
     */
    public static <E extends Event.Cancellable> EventChannel.Gate<E> gate(Class<E> type, Type generic) {
        return EventScope.GLOBAL.gate(type, generic);
    }

    /**
     * Java selects this overload for an argument declared as Event, even if the instance is cancellable.
     *
     * @return {@code event}
     */
    public static <E extends Event> E post(E event) {
        return EventScope.GLOBAL.post(event);
    }

    /**
     * @return whether a listener vetoed the post
     */
    public static boolean post(Event.Cancellable event) {
        return EventScope.GLOBAL.post(event);
    }

    /**
     * {@link EventSubscription.Group#register} on the default group of the mod registering now.
     */
    public static List<EventSubscription> register(MethodHandles.Lookup lookup, Object target) {
        return EventScope.GLOBAL.register(lookup, target);
    }

}
