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

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import net.minecraftforge.fml.common.eventhandler.ListenerList;

import java.lang.invoke.MethodHandle;

/**
 * The listener array one Forge bus dispatches for one route.
 */
public final class Lane {

    final Route route;
    final int index;

    volatile IEventListener @Nullable [] listeners;
    volatile @Nullable Dispatcher dispatcher;
    // Someone outside the post loop holds the array and may rewrite its slots
    volatile boolean exposed;
    int posts;
    private Linker.@Nullable ForgeSite site;

    Lane(Route route, int index) {
        this.route = route;
        this.index = index;
    }

    /**
     * What {@code list} dispatches on a bus, for a patched mod's post loop that won't keep the array.
     */
    public static IEventListener[] dispatched(ListenerList list, int busID) {
        return list.getClass() == ListenerList.class ? list.lane(busID).listeners() : list.getListeners(busID);
    }

    public Route route() {
        return route;
    }

    public int index() {
        return index;
    }

    public IEventListener[] listeners() {
        IEventListener[] compiled = listeners;
        return compiled != null ? compiled : route.compile(this);
    }

    /**
     * The array for a caller that may keep it, which ends direct dispatch on this lane.
     */
    public IEventListener[] expose() {
        markExposed();
        return listeners();
    }

    public void markExposed() {
        if (!exposed) {
            synchronized (Route.LOCK) {
                exposed = true;
                setDispatcher(null);
            }
        }
    }

    /**
     * @return the dispatcher, or null while the post loop has to run, such as under events.json variants. Listener
     *         interceptors keep it, since each slot asks for them on every call.
     */
    public @Nullable Dispatcher dispatcher() {
        if (!Dispatcher.ENABLED || EventRules.hasVariants(route.type())) {
            return null;
        }
        Dispatcher direct = dispatcher;
        // An empty or uncompilable lane stops counting, so its posts stay read-only
        if (direct != null || posts >= Dispatcher.COMPILE_AFTER || exposed) {
            return direct;
        }
        // Racing posts may count twice or compile twice, both harmless
        if (++posts == Dispatcher.COMPILE_AFTER) {
            IEventListener[] current = listeners();
            if (current.length != 0) {
                Dispatcher.schedule(this, current);
            }
        }
        return null;
    }

    MethodHandle link(EventBus bus) {
        synchronized (Route.LOCK) {
            if (site == null) {
                site = new Linker.ForgeSite(bus, this, dispatcher);
            }
            return site.dynamicInvoker();
        }
    }

    void setDispatcher(@Nullable Dispatcher next) {
        if (dispatcher != next) {
            dispatcher = next;
            if (site != null) {
                site.update(next);
            }
        }
    }

    void publish(IEventListener[] compiledFrom, Dispatcher compiled) {
        synchronized (Route.LOCK) {
            if (listeners == compiledFrom && !exposed) {
                setDispatcher(compiled);
            }
        }
    }

}
