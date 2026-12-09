/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.Test;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.ICustomModelLoader;
import net.minecraftforge.client.model.ModelLoaderRegistry;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * How workers share the loads of models that depend on each other.
 */
class ModelResolutionTest {

    private static final int WORKERS = 4;
    private static final ResourceLocation GLASS = new ResourceLocation("mod", "block/glass");

    private final Thread client = Thread.currentThread();
    private final Set<Thread> threads = ConcurrentHashMap.newKeySet();

    private static void run(int count, IntConsumer task) {
        ModelResolution.run(count, WORKERS, task, _ -> { }, () -> { });
    }

    private static <T> T resolve(Object key, Callable<T> load) {
        try {
            return ModelResolution.resolve(key, load, _ -> { });
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        assertThat(Uninterruptibles.awaitUninterruptibly(latch, 5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void aModelManyAskForLoadsOnce() {
        AtomicReference<Object> cache = new AtomicReference<>();
        AtomicInteger loads = new AtomicInteger();
        Set<Object> results = ConcurrentHashMap.newKeySet();
        run(16, _ -> results.add(resolve("shared", () -> {
                    // ModelLoaderRegistry finds what an earlier load cached
                    if (cache.get() == null) {
                        loads.incrementAndGet();
                        Thread.sleep(20);
                        cache.set(new Object());
                    }
                    return cache.get();
                })));
        assertThat(loads).hasValue(1);
        assertThat(results).containsExactly(cache.get());
    }

    @Test
    void aLoopAcrossThreadsFailsInsteadOfWaitingForever() {
        CountDownLatch both = new CountDownLatch(2);
        List<String> failures = new CopyOnWriteArrayList<>();
        List<String> keys = List.of("a", "b");
        AtomicInteger finished = new AtomicInteger();
        run(2, i -> {
            resolve(keys.get(i), () -> {
                both.countDown();
                await(both);
                try {
                    return ModelResolution.resolve(keys.get(1 - i), () -> "other", _ -> { });
                } catch (ModelLoaderRegistry.LoaderException e) {
                    failures.add(e.getMessage());
                    return "alone";
                }
            });
            finished.incrementAndGet();
        });
        assertThat(finished).hasValue(2);
        // Both threads may find the loop at once, and then both fail
        assertThat(failures)
                .isNotEmpty()
                .isSubsetOf("circular model dependencies, stack: [a, b, a]",
                        "circular model dependencies, stack: [b, a, b]");
    }

    @Test
    void guardedLoadersAndStepsRunOnTheClientThread() throws Exception {
        ICustomModelLoader loader = mock(ICustomModelLoader.class);
        AtomicInteger loaded = new AtomicInteger();
        when(loader.loadModel(any())).thenAnswer(_ -> {
            threads.add(Thread.currentThread());
            loaded.incrementAndGet();
            return null;
        });
        ICustomModelLoader guarded = new ModelResolution.Guarded(loader);
        Set<Integer> steps = new HashSet<>();
        ModelResolution.run(64, WORKERS, i -> resolve(i, () -> String.valueOf(guarded.loadModel(GLASS))), i -> {
            threads.add(Thread.currentThread());
            steps.add(i);
        }, () -> { });
        assertThat(loaded).hasValue(64);
        assertThat(steps).hasSize(64);
        assertThat(threads).containsExactly(client);
    }

    @Test
    void theClientThreadRunsTheHandoffOfALoadItWaitsOn() {
        CountDownLatch claimed = new CountDownLatch(1);
        run(8, _ -> {
            if (Thread.currentThread() == client) {
                await(claimed);
            }
            resolve("x", () -> {
                claimed.countDown();
                return ModelResolution.onClient(() -> threads.add(Thread.currentThread()));
            });
        });
        assertThat(threads).containsExactly(client);
    }

    /**
     * The client thread runs a worker's handoff, then asks for the key while that worker has yet to wake.
     */
    @Test
    void aFinishedHandoffIsNotTakenForALoop() {
        Set<Object> results = ConcurrentHashMap.newKeySet();
        run(20_000, i -> {
            Integer key = i / (WORKERS + 1);
            results.add(resolve(key, () -> ModelResolution.onClient(() -> key)));
        });
        assertThat(results).hasSize(20_000 / (WORKERS + 1));
    }

    @Test
    void aFailureOnTheClientThreadFreesWaitingWorkers() {
        assertThatIllegalArgumentException().isThrownBy(() -> ModelResolution.run(64, WORKERS, i -> {
            if (i > 0) {
                resolve(i, () -> ModelResolution.onClient(() -> ""));
            }
        }, _ -> {
            throw new IllegalArgumentException("step");
        }, () -> { })).withMessage("step");
        AtomicInteger loaded = new AtomicInteger();
        run(8, _ -> loaded.incrementAndGet());
        assertThat(loaded).hasValue(8);
    }

}
