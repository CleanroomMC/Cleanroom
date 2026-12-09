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
import com.cleanroommc.cleanroom.event.internal.Hooks;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;

import java.util.Objects;

/**
 * Hooks into every listener call and registration in every scope, for profilers and bridges.
 */
public final class EventHooks {

    private EventHooks() { }

    /**
     * Wraps every owned listener call in every scope until the returned hook closes.
     */
    public static Hook around(ListenerInterceptor interceptor) {
        return Hooks.around(Objects.requireNonNull(interceptor, "interceptor"))::run;
    }

    /**
     * Reports every registration and unregistration in every scope until the returned hook closes.
     */
    public static Hook observe(RegistrationObserver observer) {
        return Hooks.observe(Objects.requireNonNull(observer, "observer"))::run;
    }

    /**
     * The thread that made the post the current listener call belongs to. It differs from the current thread only
     * on a pool worker running part of a {@link Event.Concurrent} post.
     */
    public static Thread postingThread() {
        return Hooks.poster();
    }

    /**
     * An installed listener hook. Closing it twice is harmless.
     */
    @FunctionalInterface
    public interface Hook extends AutoCloseable {

        @Override
        void close();

    }

    /**
     * Wraps every listener call that has an owner, native and legacy {@code @SubscribeEvent} ones alike. Raw
     * {@code IEventListener}s a mod put into a Forge list are called as they are.
     */
    public interface ListenerInterceptor {

        /**
         * Runs right before the listener, on the thread that calls it. For an {@link Event.Concurrent} event that can
         * be a pool worker, and {@link #postingThread()} names the thread that posted.
         *
         * @return state handed to {@link #after}
         */
        @Nullable
        Object before(ListenerInfo listener, Object event);

        /**
         * Runs right after the listener, including when it threw.
         *
         * @param failure what the listener or a later interceptor's {@link #before} threw, which still propagates
         *                after this returns
         */
        void after(ListenerInfo listener, Object event, @Nullable Object state, @Nullable Throwable failure);

    }

    /**
     * Hears every listener as it joins or leaves a route, in any scope. Calls arrive on the registering thread once
     * the registry lock is released.
     */
    public interface RegistrationObserver {

        void registered(ListenerInfo listener);

        void unregistered(ListenerInfo listener);

    }

    /**
     * One listener as {@link ListenerInterceptor}s and {@link RegistrationObserver}s see it.
     *
     * @param eventType  the class the listener was registered for, or null for a Forge list no event class claimed
     * @param priority   one of {@link Event.Priority}, or any byte between them
     * @param subscriber the object or class that declared a legacy {@code @SubscribeEvent} method, or the callback itself
     * @param name       a readable description of the listener
     */
    public record ListenerInfo(@Nullable Class<?> eventType,
            byte priority,
            @Nullable ModContainer owner,
            Object subscriber,
            String name) implements Named {

        /**
         * The mod the listener belongs to, or null when nothing says which.
         */
        public @Nullable ModDescriptor mod() {
            return owner == null ? null : ModLoading.descriptor(owner);
        }

    }

}
