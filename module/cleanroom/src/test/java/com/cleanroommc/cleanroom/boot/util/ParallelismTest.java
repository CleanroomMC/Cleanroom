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

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

public class ParallelismTest {

    @Test
    void aPoolNamesItsDaemonThreadsAndKeepsTheCallersClassLoader() {
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        ClassLoader mods = new ClassLoader(previous) { };
        Thread.currentThread().setContextClassLoader(mods);
        try (ExecutorService pool = Parallelism.pool("test-pool", 1)) {
            Thread worker = Parallelism.join(pool.submit(Thread::currentThread), "no thread");

            assertThat(worker.getName()).isEqualTo("test-pool-0");
            assertThat(worker.isDaemon()).isTrue();
            assertThat(worker.getContextClassLoader()).isSameAs(mods);
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    @Test
    void anInterruptedJoinKeepsTheInterrupt() {
        Thread.currentThread().interrupt();
        assertThatIllegalStateException()
                .isThrownBy(() -> Parallelism.join(new CompletableFuture<>(), "A sprite failed"))
                .withCauseInstanceOf(InterruptedException.class);
        assertThat(Thread.interrupted()).isTrue();
    }

}
