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

import com.cleanroommc.cleanroom.event.EventHooks.ListenerInfo;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInterceptor;
import com.cleanroommc.cleanroom.event.EventHooks.RegistrationObserver;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Sneaky;

import org.apache.commons.lang3.ArrayUtils;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The installed {@link ListenerInterceptor}s and {@link RegistrationObserver}s.
 */
public final class Hooks {

    private static final ListenerInterceptor[] NO_INTERCEPTORS = new ListenerInterceptor[0];
    private static final RegistrationObserver[] NO_OBSERVERS = new RegistrationObserver[0];
    private static final Object[] NO_STATES = new Object[0];
    // Registration changes made under Route.LOCK, reported after the thread releases it
    private static final ThreadLocal<List<Change>> PENDING = ThreadLocal.withInitial(ArrayList::new);
    // Hook changes are rare
    // Let the JIT fold the empty check out of each Forge listener call
    private static final MutableCallSite INTERCEPTORS = new MutableCallSite(MethodHandles.constant(
            ListenerInterceptor[].class, NO_INTERCEPTORS));
    private static final MethodHandle READ_INTERCEPTORS = INTERCEPTORS.dynamicInvoker();

    private static volatile RegistrationObserver[] observers = NO_OBSERVERS;

    // The thread whose concurrent post a pool worker is running part of
    static final ScopedValue<Thread> POSTER = ScopedValue.newInstance();

    private Hooks() { }

    public static Thread poster() {
        return POSTER.orElse(Thread.currentThread());
    }

    public static ListenerInterceptor[] interceptors() {
        try {
            return (ListenerInterceptor[]) READ_INTERCEPTORS.invokeExact();
        } catch (Throwable failure) {
            throw new AssertionError(failure);
        }
    }

    private static void publish(ListenerInterceptor[] next) {
        INTERCEPTORS.setTarget(MethodHandles.constant(ListenerInterceptor[].class, next));
        MutableCallSite.syncAll(new MutableCallSite[] { INTERCEPTORS });
        Space.invalidateNative();
    }

    public static Runnable around(ListenerInterceptor interceptor) {
        synchronized (Route.LOCK) {
            publish(ArrayUtils.add(interceptors(), interceptor));
        }
        AtomicBoolean open = new AtomicBoolean(true);
        return () -> {
            if (open.getAndSet(false)) {
                synchronized (Route.LOCK) {
                    publish(remove(interceptors(), interceptor));
                }
            }
        };
    }

    public static Runnable observe(RegistrationObserver observer) {
        synchronized (Route.LOCK) {
            observers = ArrayUtils.add(observers, observer);
        }
        AtomicBoolean open = new AtomicBoolean(true);
        return () -> {
            if (open.getAndSet(false)) {
                synchronized (Route.LOCK) {
                    observers = remove(observers, observer);
                }
            }
        };
    }

    /**
     * If an interceptor throws, the ones before it see that failure in {@link ListenerInterceptor#after}.
     */
    public static Object[] before(ListenerInterceptor[] around, ListenerInfo listener, Object event) {
        if (around.length == 0) {
            return NO_STATES;
        }
        Object[] states = new Object[around.length];
        for (int index = 0; index < around.length; index++) {
            try {
                states[index] = around[index].before(listener, event);
            } catch (Throwable failure) {
                unwind(around, index, listener, event, states, failure);
                throw failure;
            }
        }
        return states;
    }

    /**
     * Runs in reverse, so the first interceptor wraps the rest. Every interceptor runs even if one throws. With a
     * listener failure, interceptor failures are suppressed onto it, otherwise the first one is thrown.
     */
    public static void after(ListenerInterceptor[] around, ListenerInfo listener, Object event, Object[] states,
            @Nullable Throwable failure) {
        Throwable thrown = unwind(around, around.length, listener, event, states, failure);
        if (thrown != null) {
            throw Sneaky.rethrow(thrown);
        }
    }

    private static @Nullable Throwable unwind(ListenerInterceptor[] around, int count, ListenerInfo listener,
            Object event, Object[] states, @Nullable Throwable failure) {
        Throwable thrown = null;
        for (int index = count - 1; index >= 0; index--) {
            try {
                around[index].after(listener, event, states[index], failure);
            } catch (Throwable afterFailure) {
                Throwable into = failure != null ? failure : thrown;
                if (into == null) {
                    thrown = afterFailure;
                } else if (into != afterFailure) {
                    into.addSuppressed(afterFailure);
                }
            }
        }
        return thrown;
    }

    static boolean observing() {
        return observers.length != 0;
    }

    static void changed(Entry entry, boolean registered) {
        PENDING.get().add(new Change(entry, registered));
    }

    /**
     * Reports pending changes, unless the thread still holds the registry lock and an outer call reports them.
     */
    public static void flush() {
        if (Thread.holdsLock(Route.LOCK)) {
            return;
        }
        List<Change> pending = PENDING.get();
        if (pending.isEmpty()) {
            return;
        }
        List<Change> changes = List.copyOf(pending);
        pending.clear();
        RegistrationObserver[] current = observers;
        for (Change change : changes) {
            ListenerInfo info = change.entry.info();
            for (RegistrationObserver observer : current) {
                // The change already happened, so a failing observer must not abort the caller midway
                try {
                    if (change.registered) {
                        observer.registered(info);
                    } else {
                        observer.unregistered(info);
                    }
                } catch (RuntimeException failure) {
                    CleanroomLog.events()
                            .error("Registration observer {} failed on {}", observer, info.name(), failure);
                }
            }
        }
    }

    private static <T> T[] remove(T[] array, T value) {
        for (int index = 0; index < array.length; index++) {
            if (array[index] == value) {
                return ArrayUtils.remove(array, index);
            }
        }
        return array;
    }

    private record Change(Entry entry, boolean registered) { }

}
