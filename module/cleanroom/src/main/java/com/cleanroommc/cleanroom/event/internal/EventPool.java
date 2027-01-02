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

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The threads concurrent posts fan out to. A task runs only when a thread is idle, so a post never waits behind
 * another post's work, and runs it itself otherwise.
 */
final class EventPool {

    private static final int THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, 8);
    private static final AtomicInteger COUNT = new AtomicInteger();
    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            task -> {
                Thread thread = new Worker(task);
                thread.setDaemon(true);
                return thread;
            });

    static {
        POOL.allowCoreThreadTimeOut(true);
    }

    private EventPool() { }

    /**
     * Whether the current thread is running part of a concurrent post.
     */
    static boolean inside() {
        return Thread.currentThread() instanceof Worker;
    }

    /**
     * @return false when every thread is busy, so the caller runs the task
     */
    static boolean offer(Runnable task) {
        try {
            POOL.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    private static final class Worker extends Thread {

        Worker(Runnable task) {
            super(task, "cleanroom-events-" + COUNT.getAndIncrement());
        }

    }

}
