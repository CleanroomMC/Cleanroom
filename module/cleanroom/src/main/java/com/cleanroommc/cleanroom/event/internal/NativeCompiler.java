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

import com.cleanroommc.cleanroom.event.Event.Concurrent;
import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.EventChannel.Gate;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInfo;
import com.cleanroommc.cleanroom.event.EventHooks.ListenerInterceptor;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.Sneaky;

import com.google.common.util.concurrent.Uninterruptibles;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Builds the invoker that delivers a post on a native route.
 */
final class NativeCompiler {

    private NativeCompiler() { }

    static Invoker compile(List<Entry> sorted, @Nullable Class<?> type) {
        if (sorted.isEmpty()) {
            return Invoker.EMPTY;
        }
        Entry[] entries = sorted.toArray(Entry[]::new);
        if (type != null && Concurrent.class.isAssignableFrom(type)) {
            return new Parallel(entries, Hooks.interceptors());
        }
        boolean vetoes = false;
        for (Entry entry : entries) {
            vetoes |= entry.kind == Entry.Kind.VETO;
        }
        ListenerInterceptor[] around = Hooks.interceptors();
        if (around.length != 0) {
            return new Intercepted(entries, around);
        }
        if (entries.length == 1 && entries[0].kind == Entry.Kind.CONSUMER) {
            return new One(entries[0]);
        }
        return vetoes ? new Vetoes(entries) : new Consumers(entries);
    }

    /**
     * @return whether the entry vetoed the post
     */
    @SuppressWarnings("unchecked")
    static boolean call(Entry entry, Object event, boolean vetoed) {
        switch (entry.kind) {
            case CONSUMER -> ((Consumer<Object>) entry.callback).accept(event);
            case VETO -> {
                return ((Predicate<Object>) entry.callback).test(event);
            }
            case MONITOR -> ((Gate.Monitor<Object>) entry.callback).accept(event, vetoed);
            case FORGE -> throw new AssertionError();
            default -> { }
        }
        return false;
    }

    static boolean intercept(ListenerInterceptor[] around, Entry entry, Object event, boolean vetoed) {
        ListenerInfo info = entry.info();
        Object[] states = Hooks.before(around, info, event);
        boolean result;
        try {
            result = call(entry, event, vetoed);
        } catch (Throwable failure) {
            Hooks.after(around, info, event, states, failure);
            throw failure;
        }
        Hooks.after(around, info, event, states, null);
        return result;
    }

    private static void switchOwner(ForgeLifecycle.@Nullable Slot slot, @Nullable ModContainer owner) {
        if (ModEventContext.LOG_CONTEXT || slot != null && slot.mod() != owner) {
            ModEventContext.set(slot, owner);
        }
    }

    abstract static class Invoker {

        static final Invoker EMPTY = new Invoker() {

            @Override
            boolean post(Object event) {
                return false;
            }

        };

        /**
         * @return whether a listener vetoed the post
         */
        abstract boolean post(Object event);

    }

    private static final class One extends Invoker {

        private final @Nullable ModContainer owner;
        private final Consumer<Object> listener;

        @SuppressWarnings("unchecked")
        One(Entry entry) {
            this.owner = entry.owner;
            this.listener = (Consumer<Object>) entry.callback;
        }

        @Override
        boolean post(Object event) {
            ForgeLifecycle.Slot slot = ModEventContext.slot();
            ModContainer previous = ModEventContext.enter(slot, owner);
            try {
                listener.accept(event);
            } finally {
                ModEventContext.exit(slot, previous);
            }
            return false;
        }

    }

    /**
     * No listener can veto, so every listener runs and monitors see false.
     */
    private static final class Consumers extends Invoker {

        private final Entry[] entries;

        Consumers(Entry[] entries) {
            this.entries = entries;
        }

        @Override
        @SuppressWarnings("unchecked")
        boolean post(Object event) {
            ForgeLifecycle.Slot slot = ModEventContext.slot();
            ModContainer previous = ModEventContext.mark(slot);
            try {
                for (Entry entry : entries) {
                    switchOwner(slot, entry.owner);
                    if (entry.kind == Entry.Kind.CONSUMER) {
                        ((Consumer<Object>) entry.callback).accept(event);
                    } else {
                        ((Gate.Monitor<Object>) entry.callback).accept(event, false);
                    }
                }
            } finally {
                ModEventContext.exit(slot, previous);
            }
            return false;
        }

    }

    private static final class Vetoes extends Invoker {

        private final Entry[] entries;

        Vetoes(Entry[] entries) {
            this.entries = entries;
        }

        @Override
        boolean post(Object event) {
            ForgeLifecycle.Slot slot = ModEventContext.slot();
            ModContainer previous = ModEventContext.mark(slot);
            boolean vetoed = false;
            try {
                for (Entry entry : entries) {
                    if (vetoed && !entry.receiveCanceled) {
                        continue;
                    }
                    switchOwner(slot, entry.owner);
                    vetoed |= call(entry, event, vetoed);
                }
            } finally {
                ModEventContext.exit(slot, previous);
            }
            return vetoed;
        }

    }

    /**
     * {@link Vetoes} with every call wrapped by the interceptors installed when it compiled.
     */
    private static final class Intercepted extends Invoker {

        private final Entry[] entries;
        private final ListenerInterceptor[] around;

        Intercepted(Entry[] entries, ListenerInterceptor[] around) {
            this.entries = entries;
            this.around = around;
        }

        @Override
        boolean post(Object event) {
            ForgeLifecycle.Slot slot = ModEventContext.slot();
            ModContainer previous = ModEventContext.mark(slot);
            boolean vetoed = false;
            try {
                for (Entry entry : entries) {
                    if (vetoed && !entry.receiveCanceled) {
                        continue;
                    }
                    switchOwner(slot, entry.owner);
                    vetoed |= intercept(around, entry, event, vetoed);
                }
            } finally {
                ModEventContext.exit(slot, previous);
            }
            return vetoed;
        }

    }

    /**
     * Delivery for {@link Concurrent} events. Consumers of one priority form a run, and the caller hands all but the
     * first of a run to the pool before it calls the first itself.
     */
    private static final class Parallel extends Invoker {

        private static final ScopedValue<Boolean> POSTING = ScopedValue.newInstance();

        private final Entry[] entries;
        private final ListenerInterceptor[] around;
        // Each run's end in entries, exclusive
        private final int[] ends;

        Parallel(Entry[] entries, ListenerInterceptor[] around) {
            this.entries = entries;
            this.around = around;
            int[] ends = new int[entries.length];
            int runs = 0;
            for (int i = 1; i <= entries.length; i++) {
                if (i == entries.length
                        || entries[i].priority == Priority.MONITOR
                        || entries[i].priority != entries[i - 1].priority) {
                    ends[runs++] = i;
                }
            }
            this.ends = Arrays.copyOf(ends, runs);
        }

        private static Throwable gather(@Nullable Throwable first, Throwable failure) {
            if (first == null) {
                return failure;
            }
            first.addSuppressed(failure);
            return first;
        }

        @Override
        boolean post(Object event) {
            if (POSTING.isBound() || EventPool.inside()) {
                serial(event);
            } else {
                ScopedValue.where(POSTING, true).run(() -> dispatch(event));
            }
            return false;
        }

        private void dispatch(Object event) {
            int start = 0;
            for (int end : ends) {
                if (end - start == 1) {
                    deliver(entries[start], event);
                } else {
                    fanOut(event, start, end);
                }
                start = end;
            }
        }

        /**
         * Runs every run on this thread, finishing a failed run before throwing as {@link #fanOut} does.
         */
        private void serial(Object event) {
            int start = 0;
            for (int end : ends) {
                Throwable first = null;
                for (int i = start; i < end; i++) {
                    try {
                        deliver(entries[i], event);
                    } catch (Throwable failure) {
                        first = gather(first, failure);
                    }
                }
                if (first != null) {
                    throw Sneaky.rethrow(first);
                }
                start = end;
            }
        }

        private void fanOut(Object event, int start, int end) {
            Thread poster = Thread.currentThread();
            Throwable[] failures = new Throwable[end - start];
            CountDownLatch done = new CountDownLatch(end - start - 1);
            for (int i = start + 1; i < end; i++) {
                int index = i;
                Runnable task = () -> {
                    try {
                        ScopedValue.where(Hooks.POSTER, poster).run(() -> deliver(entries[index], event));
                    } catch (Throwable failure) {
                        failures[index - start] = failure;
                    } finally {
                        done.countDown();
                    }
                };
                if (!EventPool.offer(task)) {
                    task.run();
                }
            }
            try {
                deliver(entries[start], event);
            } catch (Throwable failure) {
                failures[0] = failure;
            }
            Uninterruptibles.awaitUninterruptibly(done);
            Throwable first = null;
            for (Throwable failure : failures) {
                if (failure != null) {
                    first = gather(first, failure);
                }
            }
            if (first != null) {
                throw Sneaky.rethrow(first);
            }
        }

        private void deliver(Entry entry, Object event) {
            ForgeLifecycle.Slot slot = ModEventContext.slot();
            ModContainer previous = ModEventContext.enter(slot, entry.owner);
            try {
                if (around.length == 0) {
                    call(entry, event, false);
                } else {
                    intercept(around, entry, event, false);
                }
            } finally {
                ModEventContext.exit(slot, previous);
            }
        }

    }

}
