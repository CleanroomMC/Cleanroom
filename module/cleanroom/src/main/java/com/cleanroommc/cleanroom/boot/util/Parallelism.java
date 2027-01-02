/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.util;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Reads {@code cleanroom.threads} and {@code cleanroom.serial} for every pool Cleanroom runs.
 * Each system keeps its own pool and sizes it from {@link #threads()}.
 */
public final class Parallelism {

    private Parallelism() { }

    /**
     * The threads one pool may run, {@code min(8, cores)} by default and never below 1.
     * <p>
     * On DJ2, startup was fastest with 6 to 16 threads on 32 cores and one thread per core on 2 and 4 cores.
     */
    public static int threads() {
        return Math.max(1, Integer.getInteger("cleanroom.threads", Math.min(8,
                                Runtime.getRuntime().availableProcessors())));
    }

    /**
     * Whether work that would run on a pool runs on the calling thread instead.
     */
    public static boolean serial() {
        return Boolean.getBoolean("cleanroom.serial");
    }

    /**
     * A pool of up to {@code threads} daemon threads, named {@code name} and a number. Its threads start from the
     * thread that submits, so they inherit that thread's context class loader and thread group.
     */
    public static ExecutorService pool(String name, int threads) {
        return Executors.newFixedThreadPool(threads, Thread.ofPlatform().name(name + '-', 0).daemon().factory());
    }

    /**
     * Waits for a pool's task. An interrupt stays set on the calling thread.
     *
     * @param failure the message to throw with the task's own exception as the cause
     * @throws IllegalStateException when the task threw or the wait was interrupted
     */
    public static <T> T join(Future<T> task, String failure) {
        try {
            return task.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException(failure, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure + ", because the wait for it was interrupted", e);
        }
    }

    /**
     * What a task threw, without the wrappers futures put around it.
     */
    public static Throwable unwrap(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure;
    }

}
