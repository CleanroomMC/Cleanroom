/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Throws checked exceptions without declaring them. They arrive as they are, without a wrapper.
 * <p>
 * Java rejects a {@code catch} for a checked exception that nothing declares, so to handle one, catch
 * {@code Exception} and test its type.
 */
public final class Sneaky {

    private Sneaky() { }

    /**
     * Throws {@code failure} as is. Write {@code throw} before the call so the compiler knows control ends there.
     */
    @SuppressWarnings("unchecked")
    public static <X extends Throwable> X rethrow(Throwable failure) throws X {
        throw (X) failure;
    }

    /**
     * Runs {@code runnable} now and throws whatever it throws.
     */
    public static void run(ThrowingRunnable runnable) {
        try {
            runnable.run();
        } catch (Throwable failure) {
            throw rethrow(failure);
        }
    }

    /**
     * Calls {@code supplier} now and throws whatever it throws.
     *
     * @return what the supplier returns
     */
    public static <T> T get(ThrowingSupplier<T> supplier) {
        try {
            return supplier.get();
        } catch (Throwable failure) {
            throw rethrow(failure);
        }
    }

    /**
     * Adapts code that throws checked exceptions to a {@link Function}, for streams and other JDK APIs.
     *
     * @return a function that throws whatever {@code function} throws
     */
    public static <T, R> Function<T, R> function(ThrowingFunction<T, R> function) {
        return value -> get(() -> function.apply(value));
    }

    /**
     * Adapts code that throws checked exceptions to a {@link Consumer}, for streams and other JDK APIs.
     *
     * @return a consumer that throws whatever {@code consumer} throws
     */
    public static <T> Consumer<T> consumer(ThrowingConsumer<T> consumer) {
        return value -> run(() -> consumer.accept(value));
    }

    @FunctionalInterface
    public interface ThrowingRunnable {

        void run() throws Throwable;

    }

    @FunctionalInterface
    public interface ThrowingSupplier<T> {

        T get() throws Throwable;

    }

    @FunctionalInterface
    public interface ThrowingFunction<T, R> {

        R apply(T value) throws Throwable;

    }

    @FunctionalInterface
    public interface ThrowingConsumer<T> {

        void accept(T value) throws Throwable;

    }

}
