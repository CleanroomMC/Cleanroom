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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.event.internal.Entry;
import com.cleanroommc.cleanroom.event.internal.Hooks;
import com.cleanroommc.cleanroom.event.internal.ModEventContext;
import com.cleanroommc.cleanroom.event.internal.Route;
import com.cleanroommc.cleanroom.event.internal.Space;
import com.cleanroommc.cleanroom.event.internal.Subscribers;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * The lifetime of one listener. Closing it twice is harmless.
 */
@NullMarked
public final class EventSubscription implements AutoCloseable {

    private final long id;
    private final String ownerId;
    private final String source;
    private final Space space;

    private @Nullable Group group;
    private @Nullable Runnable remove;

    private EventSubscription(long id, Group group, Space space, String source, Runnable remove) {
        this.id = id;
        this.ownerId = group.ownerId;
        this.source = source;
        this.space = space;
        this.group = group;
        this.remove = remove;
    }

    /**
     * Its id, assigned in order within the group.
     */
    public long id() {
        return id;
    }

    /**
     * The mod id of the owning {@link Group}.
     */
    public String ownerId() {
        return ownerId;
    }

    /**
     * Describes the event and the listener's source, for logs.
     */
    public String source() {
        return source;
    }

    public synchronized boolean isClosed() {
        return remove == null;
    }

    /**
     * Removes the listener and detaches it from its {@link Group}. A post already running may still call it.
     */
    @Override
    public synchronized void close() {
        if (remove != null) {
            try {
                remove.run();
            } finally {
                remove = null;
                space.disown(this);
                if (group != null) {
                    group.forget(this);
                    group = null;
                }
            }
        }
    }

    /**
     * Owns the listeners of one mod. Each listener runs as its group's mod.
     * <p>
     * Closing a group closes every {@link EventSubscription} it still holds, newest first.
     */
    public static final class Group implements AutoCloseable {

        // One framework-managed group per mod
        // Identity, because containers do not define equality
        private static final Obj2ObjMap<ModContainer, Group> DEFAULTS = Obj2ObjMap.identity();
        // Classes whose static listeners discovery registered, so neither discovery nor a mod adds them twice
        private static final ObjSet<Class<?>> DISCOVERED = ObjSet.concurrentIdentity();

        private final ModContainer owner;
        private final String ownerId;
        private final boolean managed;
        private final ObjOrderedSet<EventSubscription> active = ObjOrderedSet.identity();

        private long nextId;
        private boolean closed;

        /**
         * A group owned by the mod registering now.
         */
        public Group() {
            this(ModEventContext.registrationOwner(null), false);
        }

        public Group(ModContainer owner) {
            this(owner, false);
        }

        /**
         * @throws IllegalArgumentException if the mod isn't loaded
         */
        public Group(ModDescriptor owner) {
            this(container(owner), false);
        }

        private Group(ModContainer owner, boolean managed) {
            this.owner = Objects.requireNonNull(owner, "owner");
            this.ownerId = owner.getModId();
            this.managed = managed;
        }

        /**
         * The framework-managed group of the mod registering now. Listeners added without a group go here. It lives
         * as long as the game and cannot be closed, but its subscriptions can.
         */
        public static Group current() {
            return defaultGroup(ModEventContext.registrationOwner(null));
        }

        public static Group defaultGroup(ModContainer owner) {
            Objects.requireNonNull(owner, "owner");
            synchronized (DEFAULTS) {
                return DEFAULTS.computeIfAbsent(owner, container -> new Group(container, true));
            }
        }

        /**
         * @throws IllegalArgumentException if the mod isn't loaded
         */
        public static Group defaultGroup(ModDescriptor owner) {
            return defaultGroup(container(owner));
        }

        /**
         * Registers the static {@link Event.Subscribe} methods of a class a mod's discovery found. A class with none
         * is left alone.
         *
         * @param reader reads the methods of {@code target}, unless they are registered already
         */
        public static void registerDiscovered(ModContainer owner, Class<?> target,
                Function<Space, List<Subscribers.Method>> reader) {
            if (!DISCOVERED.add(target)) {
                return;
            }
            boolean installed = false;
            try {
                List<Subscribers.Method> methods = reader.apply(EventScope.GLOBAL.space());
                if (!methods.isEmpty()) {
                    defaultGroup(owner).install(EventScope.GLOBAL.space(), methods);
                    installed = true;
                }
            } finally {
                if (!installed) {
                    DISCOVERED.remove(target);
                }
            }
        }

        private static ModContainer container(ModDescriptor mod) {
            ModContainer container = ModLoading.container(mod.id());
            if (container == null) {
                throw new IllegalArgumentException("Mod '" + mod.id() + "' isn't loaded, so it can't own listeners");
            }
            return container;
        }

        public ModContainer owner() {
            return owner;
        }

        public ModDescriptor mod() {
            return ModLoading.descriptor(owner);
        }

        /**
         * Registers the {@link Event.Subscribe} methods of {@code target} in {@link EventScope#GLOBAL} as one batch.
         * A post sees all of them or none, and a batch that fails installs nothing.
         *
         * @param lookup access to the methods of {@code target}
         * @param target an instance for its instance methods, or a {@link Class} for its static methods
         * @return one subscription per method
         * @throws IllegalArgumentException if {@code target} has no listener, or one is malformed or out of reach, or
         *                                  {@code target} is a class whose static listeners discovery registered
         */
        public List<EventSubscription> register(MethodHandles.Lookup lookup, Object target) {
            return register(EventScope.GLOBAL, lookup, target);
        }

        /**
         * {@link #register(MethodHandles.Lookup, Object)} in {@code scope}.
         */
        public List<EventSubscription> register(EventScope scope, MethodHandles.Lookup lookup, Object target) {
            if (scope == EventScope.GLOBAL && target instanceof Class<?> type && DISCOVERED.contains(type)) {
                throw new IllegalArgumentException("The static @Subscribe methods of " + type.getName()
                                + " were already registered by mod discovery");
            }
            Space space = scope.space();
            List<Subscribers.Method> methods = Subscribers.scan(space, lookup, target, owner);
            if (methods.isEmpty()) {
                throw new IllegalArgumentException("No @Subscribe methods on " + Subscribers.typeOf(target).getName());
            }
            return install(space, methods);
        }

        @Override
        public void close() {
            if (managed) {
                throw new UnsupportedOperationException("A mod's default EventSubscription.Group cannot be closed, "
                                + "close its subscriptions instead");
            }
            List<EventSubscription> subscriptions;
            synchronized (active) {
                closed = true;
                subscriptions = List.copyOf(active.asSet());
            }
            RuntimeException failure = null;
            for (EventSubscription subscription : subscriptions.reversed()) {
                try {
                    subscription.close();
                } catch (RuntimeException e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }

        /**
         * @param entry null for a listener events.json disabled, which gets a subscription that removes nothing
         */
        EventSubscription install(Space space, @Nullable Entry entry, String source) {
            return install(space, List.of(new Subscribers.Method(entry, source))).getFirst();
        }

        private List<EventSubscription> install(Space space, List<Subscribers.Method> methods) {
            var entries = new ArrayList<Entry>(methods.size());
            for (Subscribers.Method method : methods) {
                if (method.entry() != null) {
                    entries.add(method.entry());
                }
            }
            var out = new ArrayList<EventSubscription>(methods.size());
            // Route.LOCK first, so observers hear the batch once both locks are released
            synchronized (Route.LOCK) {
                synchronized (active) {
                    requireOpen();
                    space.requireOpen();
                    Route.install(entries);
                    for (Subscribers.Method method : methods) {
                        Entry entry = method.entry();
                        var subscription = new EventSubscription(++nextId, this, space, method.source(),
                                entry == null ? () -> { } : () -> Route.uninstall(List.of(entry)));
                        active.add(subscription);
                        space.own(subscription);
                        out.add(subscription);
                        CleanroomLog.events()
                                .debug("Event subscription {} for {} from {}", subscription.id(), ownerId,
                                        method.source());
                    }
                }
            }
            Hooks.flush();
            return List.copyOf(out);
        }

        private void forget(EventSubscription subscription) {
            synchronized (active) {
                active.remove(subscription);
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("Event subscriptions for " + ownerId + " are closed");
            }
        }

    }

}
