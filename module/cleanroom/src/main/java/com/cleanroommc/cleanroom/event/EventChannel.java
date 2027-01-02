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

import com.cleanroommc.cleanroom.event.internal.Callbacks;
import com.cleanroommc.cleanroom.event.internal.Entry;
import com.cleanroommc.cleanroom.event.internal.Space;
import com.cleanroommc.cleanroom.strata.event.EventRules;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Type;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Registers listeners for one event class in one scope. Each view is immutable, so {@link #at}, {@link #in} and
 * {@link #named} return new ones that compose.
 *
 * @param <E> the event class
 */
public sealed class EventChannel<E extends Event> permits EventChannel.Gate {

    final Space space;
    final Class<?> type;
    final @Nullable Type generic;
    final byte priority;
    final EventSubscription.@Nullable Group group;
    final boolean receiveCanceled;
    final @Nullable String name;

    EventChannel(Space space, Class<?> type, @Nullable Type generic) {
        this(space, type, generic, Event.Priority.NORMAL, null, false, null);
    }

    EventChannel(Space space, Class<?> type, @Nullable Type generic, byte priority,
            EventSubscription.@Nullable Group group, boolean receiveCanceled, @Nullable String name) {
        this.space = space;
        this.type = type;
        this.generic = generic;
        this.priority = priority;
        this.group = group;
        this.receiveCanceled = receiveCanceled;
        this.name = name;
    }

    public EventSubscription listen(Consumer<? super E> listener) {
        return install(Entry.Kind.CONSUMER, listener);
    }

    /**
     * @param priority one of {@link Event.Priority}, or any byte between them
     */
    public EventChannel<E> at(byte priority) {
        return new EventChannel<>(space, type, generic, priority, group, receiveCanceled, name);
    }

    /**
     * Names the listeners registered through the returned view, so events.json selects them as
     * {@code <modid>:<name>} and hooks and profilers show the name. Listeners may share a name.
     *
     * @param name lowercase letters, digits, {@code /}, {@code _} and {@code -}, starting with a letter
     * @throws IllegalArgumentException if {@code name} has any other shape
     */
    public EventChannel<E> named(String name) {
        return new EventChannel<>(space, type, generic, priority, group, receiveCanceled, Callbacks.checkName(name));
    }

    /**
     * Registers into {@code group} in place of the mod's default group.
     */
    public EventChannel<E> in(EventSubscription.Group group) {
        return new EventChannel<>(space, type, generic, priority, Objects.requireNonNull(group, "group"),
                receiveCanceled, name);
    }

    /**
     * Whether a post would reach a listener, counting inherited ones. Use it to skip building an expensive event.
     */
    public boolean hasListeners() {
        if (net.minecraftforge.fml.common.eventhandler.Event.class.isAssignableFrom(type)) {
            var bus = space.busFor(type);
            return bus != null
                    && bus.hasListeners(type.asSubclass(net.minecraftforge.fml.common.eventhandler.Event.class));
        }
        return space.route(type).hasListeners();
    }

    EventSubscription install(Entry.Kind kind, Object callback) {
        Objects.requireNonNull(callback, "listener");
        EventSubscription.Group owner = group == null ? EventSubscription.Group.current() : group;
        String mod = owner.owner().getModId();
        String source = type.getName() + " <- " + (name != null ? mod + ":" + name : Callbacks.className(callback));
        byte effective = kind == Entry.Kind.MONITOR ? Event.Priority.MONITOR : priority;
        EventRules.Registration rule = null;
        if (EventRules.covers(mod)) {
            Callbacks.Site site = Callbacks.site(callback);
            rule = EventRules.registration(type, generic, mod, kind, site.target(), site.declared(), site.method(),
                    name);
            if (rule != null && rule.disabled()) {
                return owner.install(space, null, source);
            }
        }
        Entry entry = Entry.of(space.route(type), kind, rule == null ? effective : rule.priority(effective), callback,
                owner.owner(), receiveCanceled, generic, null, name, rule == null ? null : rule.subscriber());
        return owner.install(space, entry, source);
    }

    /**
     * Registers listeners for one {@link Event.Cancellable} event class in one scope. Once a listener vetoes a post,
     * later listeners are skipped unless they {@link #receiveCanceled() receive canceled} posts or monitor.
     *
     * @param <E> the event class
     */
    public static final class Gate<E extends Event.Cancellable> extends EventChannel<E> {

        Gate(Space space, Class<?> type, @Nullable Type generic) {
            super(space, type, generic);
        }

        private Gate(Space space, Class<?> type, @Nullable Type generic, byte priority,
                EventSubscription.@Nullable Group group, boolean receiveCanceled, @Nullable String name) {
            super(space, type, generic, priority, group, receiveCanceled, name);
        }

        /**
         * Vetoes the post when {@code condition} answers true.
         *
         * @throws IllegalArgumentException if the priority is {@link Event.Priority#MONITOR}
         */
        public EventSubscription cancelIf(Predicate<? super E> condition) {
            return install(Entry.Kind.VETO, condition);
        }

        /**
         * Runs after every other listener, vetoed posts included, and sees the final veto state.
         */
        public EventSubscription monitor(Monitor<? super E> monitor) {
            return install(Entry.Kind.MONITOR, monitor);
        }

        @Override
        public Gate<E> at(byte priority) {
            return new Gate<>(space, type, generic, priority, group, receiveCanceled, name);
        }

        @Override
        public Gate<E> named(String name) {
            return new Gate<>(space, type, generic, priority, group, receiveCanceled, Callbacks.checkName(name));
        }

        @Override
        public Gate<E> in(EventSubscription.Group group) {
            return new Gate<>(space, type, generic, priority, Objects.requireNonNull(group, "group"), receiveCanceled,
                    name);
        }

        /**
         * Listeners registered through the returned view still run after a veto.
         */
        public Gate<E> receiveCanceled() {
            return new Gate<>(space, type, generic, priority, group, true, name);
        }

        @FunctionalInterface
        public interface Monitor<E> {

            void accept(E event, boolean canceled);

        }

    }

}
