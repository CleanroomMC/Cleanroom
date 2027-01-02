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

import com.cleanroommc.cleanroom.event.Event.Concurrent;
import com.cleanroommc.cleanroom.event.Event.Priority;

import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConcurrentTest {

    private EventScope events;

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("listeners did not overlap", e);
        }
    }

    private static void await(CountDownLatch latch) {
        assertThat(Uninterruptibles.awaitUninterruptibly(latch, 5, TimeUnit.SECONDS)).isTrue();
    }

    @BeforeEach
    void open() {
        events = Events.scope();
    }

    @AfterEach
    void close() {
        events.close();
    }

    @Test
    void eachPriorityWaitsForTheOneBeforeAndMonitorsRunOnTheCaller() {
        CountDownLatch high = new CountDownLatch(2);
        AtomicBoolean early = new AtomicBoolean();
        List<Thread> monitors = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 2; i++) {
            events.on(Notice.class).at(Priority.HIGH).listen(_ -> {
                Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);
                high.countDown();
            });
            events.on(Notice.class).listen(_ -> early.compareAndSet(false, high.getCount() != 0));
            events.on(Notice.class).at(Priority.MONITOR).listen(_ -> monitors.add(Thread.currentThread()));
        }

        events.post(new Notice(0));
        assertThat(early).isFalse();
        assertThat(monitors).containsExactly(Thread.currentThread(), Thread.currentThread());
    }

    @Test
    void theFirstFailureInRegistrationOrderIsThrownAndLaterPrioritiesSkip() {
        CountDownLatch both = new CountDownLatch(2);
        events.on(Notice.class).listen(_ -> {
            both.countDown();
            await(both);
            throw new IllegalStateException("first");
        });
        events.on(Notice.class).listen(_ -> {
            both.countDown();
            throw new IllegalStateException("second");
        });
        AtomicBoolean later = new AtomicBoolean();
        events.on(Notice.class).at(Priority.LOW).listen(_ -> later.set(true));

        assertThatThrownBy(() -> events.post(new Notice(0)))
                .hasMessage("first")
                .satisfies(failure -> assertThat(failure.getSuppressed())
                        .extracting(Throwable::getMessage)
                        .containsExactly("second"));
        assertThat(later).isFalse();
    }

    @Test
    void nestedPostsRunOnTheListenerThread() {
        List<Thread> threads = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 2; i++) {
            events.on(Inner.class).listen(inner -> {
                assertThat(Thread.currentThread()).isSameAs(inner.caller());
                threads.add(Thread.currentThread());
            });
        }
        events.on(Notice.class).listen(_ -> events.post(new Inner(Thread.currentThread())));
        events.post(new Notice(0));
        assertThat(threads).containsExactly(Thread.currentThread(), Thread.currentThread());

        threads.clear();
        events.on(Notice.class).listen(_ -> events.post(new Inner(Thread.currentThread())));
        events.post(new Notice(0));
        assertThat(threads).hasSize(4);
    }

    @Test
    void workersKnowWhichThreadPosted() {
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<Thread> posters = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 2; i++) {
            events.on(Notice.class).listen(_ -> {
                posters.add(EventHooks.postingThread());
                await(barrier);
            });
        }
        events.post(new Notice(0));
        assertThat(posters).containsOnly(Thread.currentThread()).hasSize(2);
    }

    record Notice(int value) implements Concurrent { }

    record Inner(Thread caller) implements Concurrent { }

}
