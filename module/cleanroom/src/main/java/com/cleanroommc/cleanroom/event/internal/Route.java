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

import com.cleanroommc.cleanroom.strata.event.EventRules;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.apache.commons.lang3.ArrayUtils;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.eventhandler.ASMEventHandler;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import net.minecraftforge.fml.common.eventhandler.ListenerList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * The listeners of one event class, or one Forge {@link net.minecraftforge.fml.common.eventhandler.ListenerList}, in
 * one scope. A post also reaches the listeners of every parent route.
 * <p>
 * Writes copy the entry array under {@link #LOCK} and mark the route and its children dirty. The first post after a
 * write compiles a snapshot under the lock and publishes it. User callbacks never run under the lock.
 */
public final class Route {

    /**
     * Guards every route, lane and {@link net.minecraftforge.fml.common.eventhandler.ListenerList} write.
     */
    public static final Object LOCK = new Object();

    private static final Entry[] NONE = new Entry[0];
    private static final Comparator<Entry> ORDER = Comparator.comparingInt(entry -> -entry.priority);
    // Routes holding each legacy handler, so removal finds the copies a custom ListenerList forwarded elsewhere
    private static final Obj2ObjMap<IEventListener, List<Route>> HOLDERS = Obj2ObjMap.identity();

    final Space space;
    final boolean forge;
    private final @Nullable ListenerList list;
    private final @Nullable Class<?> type;
    private final @Nullable Route parent;

    private @Nullable List<Route> children;
    private Entry[] entries = NONE;
    private Lane[] lanes = new Lane[0];
    private volatile NativeCompiler.@Nullable Invoker invoker;

    Route(Space space, @Nullable Route parent, @Nullable ListenerList list, @Nullable Class<?> type) {
        this.space = space;
        this.parent = parent;
        this.forge = list != null;
        this.list = list;
        this.type = type;
        if (parent != null) {
            if (parent.children == null) {
                parent.children = new ArrayList<>();
            }
            parent.children.add(this);
        }
    }

    /**
     * Installs entries as one batch. A post sees all of them or none.
     *
     * @throws IllegalStateException if a route's scope is closed
     */
    public static void install(List<Entry> batch) {
        synchronized (LOCK) {
            for (Entry entry : batch) {
                entry.route.space.requireOpen();
            }
            for (Entry entry : batch) {
                entry.route.add(entry);
            }
        }
        Hooks.flush();
    }

    public static void uninstall(List<Entry> batch) {
        synchronized (LOCK) {
            for (Entry entry : batch) {
                entry.route.drop(each -> each == entry);
            }
        }
        Hooks.flush();
    }

    /**
     * The Forge lists in one scope that hold a legacy handler, wherever a custom list forwarded it.
     *
     * @return null when the handler is not tracked, so the caller has to search every list
     */
    public static @Nullable List<ListenerList> holders(Space space, IEventListener listener) {
        synchronized (LOCK) {
            List<Route> routes = HOLDERS.get(listener);
            if (routes == null) {
                return listener instanceof ASMEventHandler ? List.of() : null;
            }
            List<ListenerList> lists = new ArrayList<>(routes.size());
            for (Route route : routes) {
                if (route.space == space && route.list != null && !lists.contains(route.list)) {
                    lists.add(route.list);
                }
            }
            return lists;
        }
    }

    public Lane lane(int index) {
        Lane[] current = lanes;
        if (index < current.length && current[index] != null) {
            return current[index];
        }
        synchronized (LOCK) {
            if (index >= lanes.length) {
                lanes = Arrays.copyOf(lanes, index + 1);
            }
            if (lanes[index] == null) {
                lanes[index] = new Lane(this, index);
            }
            return lanes[index];
        }
    }

    /**
     * Whether a post on this native route reaches any listener, inherited and monitoring ones included.
     */
    public boolean hasListeners() {
        return invoker() != NativeCompiler.Invoker.EMPTY;
    }

    /**
     * Delivers a post on a native route.
     *
     * @return whether a listener vetoed it
     */
    public boolean post(Object event) {
        return invoker().post(event);
    }

    /**
     * Puts a legacy listener on one lane, after its equals in priority.
     */
    public void addForge(byte priority, int lane, IEventListener listener) {
        synchronized (LOCK) {
            if (space.isClosed()) {
                return;
            }
            add(Entry.forge(this, priority, lane, listener, EventRules.staged()));
        }
        Hooks.flush();
    }

    /**
     * Removes the first copy of a legacy listener from each priority on one lane, like Forge did.
     */
    public void removeForge(IEventListener listener, int lane) {
        boolean[] seen = new boolean[256];
        synchronized (LOCK) {
            drop(entry -> {
                if (entry.kind != Entry.Kind.FORGE
                        || entry.callback != listener
                        || entry.lane != lane
                        || seen[entry.priority & 0xFF]) {
                    return false;
                }
                seen[entry.priority & 0xFF] = true;
                return true;
            });
        }
        Hooks.flush();
    }

    /**
     * Drops the entries of one lane, and the native ones too when the scope has no other lane.
     */
    public void clearLane(int lane) {
        synchronized (LOCK) {
            boolean only = space.lanes() == 1;
            drop(entry -> entry.lane == lane || only && entry.lane == Entry.ALL_LANES);
        }
        Hooks.flush();
    }

    /**
     * Own and inherited entries in the order a post on {@code lane} reaches them, for diagnostics.
     *
     * @param lane {@link Entry#ALL_LANES} for a native route
     */
    public List<Entry> listeners(int lane) {
        synchronized (LOCK) {
            List<Entry> out = sorted();
            out.removeIf(entry -> entry.lane != Entry.ALL_LANES && entry.lane != lane);
            return out;
        }
    }

    /**
     * How many entries {@code owner} put on this route before {@code entry}, across every lane.
     */
    int ordinal(Entry entry, ModContainer owner) {
        synchronized (LOCK) {
            int count = 0;
            for (Entry each : entries) {
                if (each == entry) {
                    return count;
                }
                if (each.owner() == owner) {
                    count++;
                }
            }
            return -1;
        }
    }

    /**
     * The event class of this route, which a Forge route learns from its list.
     */
    @Nullable
    Class<?> type() {
        return list != null ? list.eventType() : type;
    }

    boolean root() {
        return parent == null;
    }

    void clear() {
        drop(_ -> true);
    }

    void invalidate() {
        invoker = null;
        for (Lane lane : lanes) {
            if (lane != null) {
                lane.listeners = null;
                lane.setDispatcher(null);
                lane.posts = 0;
            }
        }
        if (children != null) {
            for (Route child : children) {
                child.invalidate();
            }
        }
    }

    IEventListener[] compile(Lane lane) {
        synchronized (LOCK) {
            IEventListener[] compiled = lane.listeners;
            if (compiled == null) {
                Class<?> event = list == null ? null : list.eventType();
                lane.listeners = compiled = event != null && EventRules.disabled(event)
                        ? ForgeCompiler.DISABLED
                        : ForgeCompiler.compile(sorted(), lane.index);
            }
            return compiled;
        }
    }

    private void add(Entry entry) {
        entries = ArrayUtils.add(entries, entry);
        if (entry.kind == Entry.Kind.FORGE && entry.callback instanceof ASMEventHandler handler) {
            HOLDERS.computeIfAbsent(handler, _ -> new ArrayList<>(1)).add(this);
        }
        if (Hooks.observing()) {
            Hooks.changed(entry, true);
        }
        invalidate();
    }

    private void drop(Predicate<Entry> dropped) {
        var kept = new ArrayList<Entry>(entries.length);
        for (Entry entry : entries) {
            if (dropped.test(entry)) {
                forget(entry);
            } else {
                kept.add(entry);
            }
        }
        if (kept.size() != entries.length) {
            entries = kept.toArray(NONE);
            invalidate();
        }
    }

    private void forget(Entry entry) {
        if (Hooks.observing()) {
            Hooks.changed(entry, false);
        }
        if (entry.kind != Entry.Kind.FORGE) {
            return;
        }
        List<Route> holders = HOLDERS.get((IEventListener) entry.callback);
        if (holders != null && holders.remove(this) && holders.isEmpty()) {
            HOLDERS.remove((IEventListener) entry.callback);
        }
    }

    private NativeCompiler.Invoker invoker() {
        NativeCompiler.Invoker compiled = invoker;
        if (compiled != null) {
            return compiled;
        }
        synchronized (LOCK) {
            if (invoker == null) {
                invoker = type != null && EventRules.disabled(type)
                        ? NativeCompiler.Invoker.EMPTY
                        : NativeCompiler.compile(sorted(), type);
            }
            return invoker;
        }
    }

    /**
     * Own and inherited entries by priority, then events.json order, then nearest route first, then registration
     * order.
     */
    private List<Entry> sorted() {
        var out = new ArrayList<Entry>();
        for (Route route = this; route != null; route = route.parent) {
            out.addAll(Arrays.asList(route.entries));
        }
        out.sort(ORDER);
        EventRules.order(type(), out);
        return out;
    }

}
