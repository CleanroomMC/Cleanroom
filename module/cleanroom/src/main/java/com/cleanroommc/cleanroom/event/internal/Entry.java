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

import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.EventChannel.Gate;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInfo;
import com.cleanroommc.cleanroom.strata.event.EventRules;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.eventhandler.ASMEventHandler;
import net.minecraftforge.fml.common.eventhandler.IEventListener;

import java.lang.reflect.Type;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One listener in a {@link Route}.
 */
public final class Entry {

    /**
     * The lane of an entry every lane of its scope hears.
     */
    public static final int ALL_LANES = -1;

    final Route route;
    final Kind kind;
    final byte priority;
    final int lane;
    final Object callback;
    final @Nullable ModContainer owner;
    final boolean receiveCanceled;
    final @Nullable Type generic;
    final @Nullable IEventListener forgeView;
    private final @Nullable Object subscriber;
    private final @Nullable String name;
    private final EventRules.@Nullable Subscriber rule;

    private volatile @Nullable ListenerInfo info;

    private Entry(Route route, Kind kind, byte priority, int lane, Object callback, @Nullable ModContainer owner,
            boolean receiveCanceled, @Nullable Type generic, @Nullable Object subscriber, @Nullable String name,
            EventRules.@Nullable Subscriber rule) {
        this.route = route;
        this.kind = kind;
        this.priority = priority;
        this.lane = lane;
        this.callback = callback;
        this.owner = owner;
        this.receiveCanceled = receiveCanceled || priority == Priority.MONITOR;
        this.generic = generic;
        this.subscriber = subscriber;
        this.name = name;
        this.rule = rule;
        this.forgeView = kind == Kind.FORGE ? (IEventListener) callback : route.forge ? new NativeListener(this) : null;
    }

    /**
     * A listener from the native API. It hears every lane.
     *
     * @param generic    the type a generic Forge event must carry, by identity, or null for every post
     * @param subscriber what declared the listener method, or null for the callback itself
     * @param name       how hooks and profilers name the listener, or null to name it after the callback
     * @param rule       what events.json order rules match the listener by, or null when none order its mod
     */
    public static Entry of(Route route, Kind kind, byte priority, Object callback, @Nullable ModContainer owner,
            boolean receiveCanceled, @Nullable Type generic, @Nullable Object subscriber, @Nullable String name,
            EventRules.@Nullable Subscriber rule) {
        if (kind == Kind.FORGE) {
            throw new IllegalArgumentException("Forge listeners come from ListenerList");
        }
        if (kind == Kind.VETO && priority == Priority.MONITOR) {
            throw new IllegalArgumentException("A monitor cannot veto an event");
        }
        if (generic != null && !route.forge) {
            throw new IllegalArgumentException("Only generic Forge events take a generic type");
        }
        Entry entry = new Entry(route, kind, priority, ALL_LANES, callback, owner, receiveCanceled, generic, subscriber,
                name, rule);
        if (rule != null) {
            EventRules.remember(entry.forgeView != null ? entry.forgeView : entry, rule);
        }
        return entry;
    }

    /**
     * A listener a mod or the legacy bus put in a {@link net.minecraftforge.fml.common.eventhandler.ListenerList}.
     */
    static Entry forge(Route route, byte priority, int lane, IEventListener listener,
            EventRules.@Nullable Subscriber rule) {
        return new Entry(route, Kind.FORGE, priority, lane, listener, null, false, null, null, null, rule);
    }

    public Kind kind() {
        return kind;
    }

    public byte priority() {
        return priority;
    }

    public EventRules.@Nullable Subscriber rule() {
        return rule;
    }

    /**
     * What selectors match this listener by, for diagnostics. Without a rule naming its mod, the ordinal counts the
     * mod's entries still on the route, which misses disabled and removed ones.
     *
     * @return null for a raw legacy listener with no owner
     */
    public EventRules.@Nullable Subscriber identity() {
        if (rule != null) {
            return rule;
        }
        ListenerInfo info = info();
        Class<?> event = route.type();
        if (info.owner() == null || event == null) {
            return null;
        }
        String mod = info.owner().getModId();
        int ordinal = route.ordinal(this, info.owner());
        if (kind == Kind.FORGE) {
            // A legacy handler reads "ASM: <target> <method><descriptor>"
            String readable = info.name();
            int open = readable.indexOf('(');
            int space = open < 0 ? -1 : readable.lastIndexOf(' ', open);
            String target = Subscribers.typeOf(info.subscriber()).getName();
            return new EventRules.Subscriber(mod, target, target, space < 0
                            ? null
                            : readable.substring(space + 1, open),
                    null, event, null, ordinal);
        }
        if (subscriber != null && name != null) {
            int dot = name.lastIndexOf('.');
            String declared = name.substring(0, dot);
            String method = name.substring(dot + 1);
            return new EventRules.Subscriber(mod, Subscribers.typeOf(subscriber).getName(), declared, method,
                    Subscribers.name(subscriber, declared, method, event), event, null, ordinal);
        }
        Callbacks.Site site = Callbacks.site(callback);
        return new EventRules.Subscriber(mod, site.target(), site.declared(), site.method(), name, event, null,
                ordinal);
    }

    @Nullable
    ModContainer owner() {
        return owner != null ? owner : info().owner();
    }

    ListenerInfo info() {
        ListenerInfo current = info;
        if (current == null) {
            info = current = callback instanceof ASMEventHandler handler
                    ? handler.info()
                    : new ListenerInfo(route.type(), priority, owner, subscriber != null ? subscriber : callback,
                            name != null ? name : Callbacks.site(callback).label());
        }
        return current;
    }

    public enum Kind {

        /**
         * A {@link Consumer}.
         */
        CONSUMER,
        /**
         * A {@link Predicate} whose true result vetoes the post.
         */
        VETO,
        /**
         * A {@link Gate.Monitor}.
         */
        MONITOR,
        /**
         * An {@link IEventListener} put on a Forge route through the legacy API.
         */
        FORGE

    }

}
