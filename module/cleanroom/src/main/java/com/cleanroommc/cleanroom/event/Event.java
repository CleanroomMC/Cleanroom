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

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class or record as an event. Post it with {@link Events#post(Event)} and listen with {@link Events#on}.
 * <p>
 * A post reaches the listeners of the event class and of every superclass that is an event. Listeners cannot register
 * for an event interface.
 */
public interface Event {

    /**
     * The answer listeners give to a {@link WithResult} event.
     */
    enum Result {

        DENY,
        DEFAULT,
        ALLOW

    }

    /**
     * An event that listeners can veto through {@link Events#gate}. A veto applies only to the current post.
     */
    interface Cancellable extends Event { }

    /**
     * An event whose listeners may run at the same time. Listeners of one priority overlap, each priority waits for
     * the one before it, and monitors run on the posting thread after the rest.
     * <p>
     * A post with one listener at a priority, a post made from a listener of another concurrent post, and a post made
     * while every pool thread is busy run that work on the posting thread instead. When listeners throw, the first one
     * in registration order is thrown once its priority finishes, and later priorities don't run.
     * <p>
     * Only for notifications whose listeners don't share state, or guard it themselves. A concurrent event can't be
     * {@link Cancellable} or a Forge event.
     */
    interface Concurrent extends Event { }

    /**
     * An event whose listeners answer with a {@link Result}.
     */
    interface WithResult extends Event {

        Result result();

        void result(Result result);

    }

    /**
     * Marks a listener method. The method takes one event parameter and returns {@code void}. On a
     * {@link Cancellable} event it may return {@code boolean} instead, and returning true vetoes the post.
     * <p>
     * Mod discovery registers static methods in {@link EventScope#GLOBAL} on its own, in a Cleanroom mod's classes
     * and in a Forge mod's {@code @EventBusSubscriber} classes. Register anything else with
     * {@link EventScope#register}, such as an instance for its instance methods, or a class for another scope.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface Subscribe {

        byte priority() default Priority.NORMAL;

        /**
         * Whether the listener still runs after an earlier listener vetoed the post.
         */
        boolean receiveCanceled() default false;

        /**
         * A name events.json selects the listener by as {@code <modid>:<name>}, next to its class and method. Empty
         * for none.
         *
         * @see EventChannel#named
         */
        String name() default "";

    }

    /**
     * Listener priorities. Higher values run first, and listeners of equal priority run in registration order.
     */
    final class Priority {

        public static final byte HIGHEST = Byte.MAX_VALUE;
        public static final byte HIGH = 64;
        public static final byte NORMAL = 0;
        public static final byte LOW = -64;
        public static final byte LOWEST = Byte.MIN_VALUE + 1;
        /**
         * Runs after every other listener. On an {@link EventChannel.Gate} it also hears vetoed posts and sees the
         * final veto state.
         */
        public static final byte MONITOR = Byte.MIN_VALUE;

        private Priority() { }

    }

}
