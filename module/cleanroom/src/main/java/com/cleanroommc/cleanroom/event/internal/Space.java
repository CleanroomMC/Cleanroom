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
import com.cleanroommc.cleanroom.event.Event.Concurrent;
import com.cleanroommc.cleanroom.event.EventScope;
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.vectra.api.list.ints.IntList;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.ListenerList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * The state behind one {@link com.cleanroommc.cleanroom.event.EventScope}. Each Forge {@link EventBus} over it is one lane,
 * with its own {@code busID}. Native routes live here, Forge routes in their {@code ListenerList}.
 */
@HideFromUserdev
public final class Space {

    // Guarded by Route.LOCK
    private static final Space CLOSED_TOMBSTONE = new Space(-1);

    private static Space[] byBus = new Space[0];
    private static int[] laneByBus = new int[0];

    static {
        CLOSED_TOMBSTONE.closed = true;
    }

    private final List<EventBus> buses = new ArrayList<>(1);
    private final IntList busIDs = IntList.create(1);
    private final List<Route> routes = new ArrayList<>();
    // Guarded by Route.LOCK
    // What closing the scope closes, empty for the global one since it never closes
    private final ObjOrderedSet<EventSubscription> subscriptions = ObjOrderedSet.identity();
    private final Obj2ObjMap<Class<?>, Route> created = Obj2ObjMap.identity();
    private final ClassValue<Route> nativeRoutes = new ClassValue<>() {

        @Override
        protected Route computeValue(Class<?> type) {
            synchronized (Route.LOCK) {
                Route route = created.get(type);
                if (route == null) {
                    if (Concurrent.class.isAssignableFrom(type) && Cancellable.class.isAssignableFrom(type)) {
                        throw new IllegalArgumentException(type.getName()
                                        + " is concurrent, so it can't be cancellable");
                    }
                    Class<?> parent = type.getSuperclass();
                    route = track(new Route(Space.this,
                            parent != null && Event.class.isAssignableFrom(parent) ? nativeRoutes.get(parent) : null,
                            null, type));
                    created.put(type, route);
                }
                return route;
            }
        }

    };
    private final Obj2ObjMap<Class<?>, EventBus> postLanes = Obj2ObjMap.identity();
    private final ClassValue<Optional<EventBus>> postBus = new ClassValue<>() {

        @Override
        protected Optional<EventBus> computeValue(Class<?> type) {
            // MinecraftForge's initializer tells the global space which bus each worldgen event posts on
            // Run it before caching, and outside the lock, since another thread may be initializing it
            if (Space.this == EventScope.GLOBAL.space()) {
                Index.get().ensureInitialized(MinecraftForge.class);
            }
            synchronized (Route.LOCK) {
                for (Class<?> at = type; at != null; at = at.getSuperclass()) {
                    EventBus bus = postLanes.get(at);
                    if (bus != null) {
                        return Optional.of(bus);
                    }
                }
                return Optional.ofNullable(bus());
            }
        }

    };
    private final int base;

    private volatile boolean closed;

    private Space(int base) {
        this.base = base;
    }

    /**
     * @return {@code type}
     * @throws IllegalArgumentException if no post can reach a listener of {@code type}, or its markers conflict
     */
    public static Class<?> listenable(Class<?> type) {
        if (type.isInterface()) {
            throw new IllegalArgumentException(type.getName()
                            + " is an interface, and posts only route through classes");
        }
        if (Concurrent.class.isAssignableFrom(type)
                && (Cancellable.class.isAssignableFrom(type)
                        || net.minecraftforge.fml.common.eventhandler.Event.class.isAssignableFrom(type))) {
            throw new IllegalArgumentException(type.getName()
                            + " is concurrent, so it can't be cancellable or a Forge event");
        }
        return type;
    }

    /**
     * A new space whose first lane is {@code bus}.
     */
    public static Space create(EventBus bus, int busID) {
        synchronized (Route.LOCK) {
            Space space = new Space(busID);
            space.join(bus, busID);
            return space;
        }
    }

    /**
     * The space of a bus, or a space of its own for an id no bus took, which a mod can still pass to a list.
     */
    public static Space ofBus(int busID) {
        synchronized (Route.LOCK) {
            Space space = busID < byBus.length ? byBus[busID] : null;
            if (space == null) {
                space = new Space(busID);
                if (busID >= byBus.length) {
                    byBus = Arrays.copyOf(byBus, busID + 1);
                    laneByBus = Arrays.copyOf(laneByBus, busID + 1);
                }
                byBus[busID] = space;
            }
            return space;
        }
    }

    /**
     * Drops every compiled array and invoker, so each compiles again with the current rules.
     */
    public static void invalidateAll() {
        invalidate(true);
    }

    public static int laneOf(int busID) {
        synchronized (Route.LOCK) {
            return busID < laneByBus.length ? laneByBus[busID] : 0;
        }
    }

    /**
     * Drops the native invokers only. Forge lanes read the interceptors on every call, so their dispatchers stay.
     */
    static void invalidateNative() {
        invalidate(false);
    }

    private static void invalidate(boolean forge) {
        synchronized (Route.LOCK) {
            ObjSet<Space> seen = ObjSet.identity();
            for (Space space : byBus) {
                if (space != null && seen.add(space)) {
                    // Invalidating a route reaches its children
                    for (Route route : space.routes) {
                        if (route.root() && (forge || !route.forge)) {
                            route.invalidate();
                        }
                    }
                }
            }
        }
    }

    /**
     * Adds {@code bus} as another lane of this space.
     */
    public void join(EventBus bus, int busID) {
        synchronized (Route.LOCK) {
            if (busID >= byBus.length) {
                byBus = Arrays.copyOf(byBus, busID + 1);
                laneByBus = Arrays.copyOf(laneByBus, busID + 1);
            }
            byBus[busID] = this;
            laneByBus[busID] = buses.size();
            buses.add(bus);
            busIDs.add(busID);
        }
    }

    /**
     * The busID of the first lane, where the space's Forge routes are created.
     */
    public int base() {
        return base;
    }

    public int lanes() {
        return Math.max(1, buses.size());
    }

    /**
     * The Forge bus of the first lane.
     */
    public @Nullable EventBus bus() {
        return buses.isEmpty() ? null : buses.getFirst();
    }

    /**
     * Makes posts of {@code type} and its subclasses that do not name a lane go to {@code bus}, one of this space's
     * buses. Call it before the first post of the type.
     */
    public void postOn(Class<?> type, EventBus bus) {
        synchronized (Route.LOCK) {
            if (bus.space() != this) {
                throw new IllegalArgumentException("The bus is not a lane of this space");
            }
            postLanes.put(type, bus);
        }
    }

    /**
     * The bus a post of a Forge event class goes through.
     */
    public @Nullable EventBus busFor(Class<?> type) {
        return postBus.get(type).orElse(null);
    }

    /**
     * The index of the lane that is {@code bus}, one of this space's buses.
     */
    public int indexOf(EventBus bus) {
        synchronized (Route.LOCK) {
            return buses.indexOf(bus);
        }
    }

    /**
     * The route of an event class. A Forge event's route belongs to its {@code ListenerList}.
     */
    @SuppressWarnings("unchecked")
    public Route route(Class<?> type) {
        if (net.minecraftforge.fml.common.eventhandler.Event.class.isAssignableFrom(type)) {
            return EventBus.listenerList((Class<? extends net.minecraftforge.fml.common.eventhandler.Event>) type)
                    .lane(base)
                    .route();
        }
        return nativeRoutes.get(type);
    }

    /**
     * Registers a route so closing the space empties it.
     */
    public Route track(Route route) {
        synchronized (Route.LOCK) {
            if (closed) {
                route.clear();
            } else {
                routes.add(route);
            }
            return route;
        }
    }

    public Route forgeRoute(@Nullable Route parent, ListenerList list) {
        return track(new Route(this, parent, list, null));
    }

    public boolean isClosed() {
        return closed;
    }

    public void own(EventSubscription subscription) {
        synchronized (Route.LOCK) {
            if (this != EventScope.GLOBAL.space()) {
                subscriptions.add(subscription);
            }
        }
    }

    public void disown(EventSubscription subscription) {
        synchronized (Route.LOCK) {
            subscriptions.remove(subscription);
        }
    }

    /**
     * @return the subscriptions still open, for the caller to close outside {@code Route.LOCK}
     */
    public List<EventSubscription> close() {
        List<EventSubscription> open;
        synchronized (Route.LOCK) {
            closed = true;
            open = List.copyOf(subscriptions.asSet());
            subscriptions.clear();
            for (Route route : routes) {
                route.clear();
            }
            // Replace byBus slots with a shared closed tombstone so stale bus IDs never reuse a fresh space
            // while allowing this closed Space and its EventBus/ClassValue state to be garbage-collected
            routes.clear();
            created.forEach((type, _) -> nativeRoutes.remove(type));
            created.clear();
            postLanes.clear();
            buses.clear();
            for (int i = 0; i < busIDs.size(); i++) {
                int busID = busIDs.get(i);
                if (busID >= 0 && busID < byBus.length && byBus[busID] == this) {
                    byBus[busID] = CLOSED_TOMBSTONE;
                }
                ListenerList.forget(busID);
            }
            busIDs.clear();
        }
        Hooks.flush();
        return open;
    }

    public void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Scope is closed");
        }
    }

}
