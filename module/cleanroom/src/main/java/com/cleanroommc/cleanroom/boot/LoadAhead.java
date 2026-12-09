/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.cleanroom.cache.Persist;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import org.spongepowered.asm.mixin.throwables.MixinError;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Records the classes the game loader defines in a launch, each with its epoch and the lifecycle pass when it was
 * defined. The epoch counts the transformer steps registered and the times mixins were queued since the first pass. The
 * next launch defines them ahead on a pool, each no earlier than that pass and that epoch, so their reads and transforms
 * leave the threads that need them.
 * <p>
 * Ahead means without initialization, through the same pipeline as any load. A thread that asks for a class the pool
 * is defining waits for it, and one the pool hasn't reached yet the thread defines itself.
 */
final class LoadAhead {

    private static final String ENTRY = "trace";
    private static final int MAGIC = 0x4C545243;
    private static final int FORMAT = 3;
    /**
     * The pass of a class that never loads ahead.
     */
    private static final int NEVER = Integer.MAX_VALUE;
    /**
     * The entry this worker is defining. Classes it loads during definition are recorded under that entry.
     */
    private static final ThreadLocal<Traced> AHEAD = new ThreadLocal<>();

    private final GameLoader loader;
    private final Persist store = Persist.store(ENTRY, Instance.CLEANROOM, Instance.MODS).version(FORMAT);
    private final Queue<Traced> recorded = new ConcurrentLinkedQueue<>();
    /**
     * Mixin targets that loaded before their mixins, in this launch or an earlier one. What loaded them early may be
     * gone by the next launch, but loading them ahead would repeat it in every launch.
     */
    private final ObjSet<String> tooEarly = ObjSet.concurrent();
    private final AtomicInteger ran = new AtomicInteger();
    private final AtomicInteger failed = new AtomicInteger();

    private @Nullable CompletableFuture<List<Traced>> previous;
    private @Nullable ExecutorService pool;
    private int next;
    private int epoch;
    /**
     * How many early targets the written trace holds, -1 before it is written
     */
    private int earlyWritten = -1;
    private volatile int pass = -1;
    private volatile boolean recording = true;

    private LoadAhead(GameLoader loader) {
        this.loader = loader;
    }

    /**
     * @return null when {@code cleanroom.loader.ahead} is false, which it defaults to on one core, since there the
     * pool only takes turns with the threads that need the classes. {@code cleanroom.serial} defaults it to false too,
     * so no Cleanroom thread runs legacy transformers beside the game's own
     */
    static @Nullable LoadAhead open(GameLoader loader) {
        boolean ahead = Runtime.getRuntime().availableProcessors() > 1 && !Parallelism.serial();
        return Boolean.parseBoolean(System.getProperty("cleanroom.loader.ahead", Boolean.toString(ahead)))
                ? new LoadAhead(loader)
                : null;
    }

    private static byte[] serialize(List<Traced> all) {
        BytesWriter out = new BytesWriter();
        out.int32(MAGIC)
                .list(all, (to, traced) -> to.text(traced.name)
                                .varUnsignedInt(traced.epoch)
                                .varUnsignedInt(traced.pass));
        return out.toArray();
    }

    /**
     * The first pass reads the last launch's trace, and starts it.
     *
     * @param epoch the epoch at the pass's start
     */
    synchronized void pass(int pass, int epoch) {
        if (!recording) {
            return;
        }
        this.epoch = epoch;
        this.pass = pass;
        if (previous == null) {
            previous = CompletableFuture.supplyAsync(this::read,
                    task -> Thread.ofVirtual().name("cleanroom-boot-trace-0").start(task));
            previous.thenRun(this::release);
        } else {
            release();
        }
    }

    /**
     * @param epoch the transformer steps registered and the times mixins were queued since the first pass, which has
     *              started
     */
    synchronized void epoch(int epoch) {
        this.epoch = epoch;
        release();
    }

    /**
     * Records a class the game loader defined, once the first pass started.
     *
     * @param epoch the same count {@link #epoch(int)} takes, or -1 when it was read before the first pass
     */
    void defined(String internal, int epoch) {
        if (!recording) {
            return;
        }
        Traced ahead = AHEAD.get();
        if (ahead != null) {
            recorded.add(new Traced(internal, ahead.epoch, ahead.pass));
        } else if (epoch >= 0 && pass >= 0) {
            recorded.add(new Traced(internal, epoch, pass));
        }
    }

    void loadedTooEarly(String internal) {
        tooEarly.add(internal);
    }

    /**
     * Ends the trace and writes it behind, the first time. Classes still queued are left to the threads that need them.
     * The pool isn't interrupted, since an interrupt closes the file channels a read is using.
     *
     * @param flush whether to wait for the write
     */
    synchronized void finish(boolean flush) {
        if (recording && previous != null) {
            // Wait for any in-flight previous-trace read so its NEVER entries are preserved in tooEarly
            previous.join();
            if (pool != null) {
                pool.shutdown();
            }
            CleanroomLog.boot()
                    .debug("Defined {} classes ahead, {} failed, and traced {} for the next launch", ran.get(),
                            failed.get(), recorded.size());
            write(new ArrayList<>(recorded));
            recorded.clear();
            previous = null;
        } else if (earlyWritten >= 0 && tooEarly.size() > earlyWritten) {
            // Found after the trace was written, as by joining a server
            store.flush();
            write(new ArrayList<>(read()));
        }
        recording = false;
        if (flush) {
            store.flush();
        }
    }

    private void write(List<Traced> all) {
        earlyWritten = tooEarly.size();
        tooEarly.forEach(name -> all.add(new Traced(name, 0, NEVER)));
        store.put(ENTRY, () -> serialize(all));
    }

    /**
     * Submits each traced class whose pass and epoch have come, in the order they were defined, once the trace is read.
     */
    private synchronized void release() {
        if (!recording || previous == null || !previous.isDone()) {
            return;
        }
        List<Traced> all = previous.join();
        while (next < all.size()) {
            Traced traced = all.get(next);
            if (traced.pass > pass || traced.pass == pass && traced.epoch > epoch) {
                return;
            }
            next++;
            // The pass closed short of this epoch, so the class is left to the thread that needs it
            if (traced.epoch > epoch) {
                continue;
            }
            if (pool == null) {
                pool = Parallelism.pool("cleanroom-boot-ahead", Parallelism.threads());
            }
            pool.execute(() -> define(traced));
        }
    }

    private void define(Traced traced) {
        String name = traced.name.replace('/', '.');
        if (!recording
                || loader.loaded(name) != null
                || loader.isClassLoaderExcluded(name)
                || !loader.holds(traced.name)) {
            return;
        }
        AHEAD.set(traced);
        try {
            if (!tooEarly.isEmpty() && loader.wouldLoad(traced.name, tooEarly)) {
                return;
            }
            Class.forName(name, false, loader);
            ran.incrementAndGet();
        } catch (ClassNotFoundException | LinkageError | MixinError | RuntimeException e) {
            // It leaves the trace, as only defined classes are recorded
            failed.incrementAndGet();
            CleanroomLog.boot().debug("Could not define {} ahead", name, e);
        } finally {
            AHEAD.remove();
        }
    }

    /**
     * Sorted by pass, then epoch, since classes defined ahead are recorded under the entry they were defined for.
     */
    private List<Traced> read() {
        try {
            byte[] bytes = store.get(ENTRY);
            if (bytes == null) {
                return List.of();
            }
            BytesReader in = new BytesReader(bytes);
            if (in.int32() != MAGIC) {
                throw new IllegalStateException("Not a load trace");
            }
            List<Traced> all = new ArrayList<>();
            for (Traced traced : in.list(from -> new Traced(from.text(), from.varUnsignedInt(),
                    from.varUnsignedInt()))) {
                if (traced.pass == NEVER) {
                    tooEarly.add(traced.name);
                } else {
                    all.add(traced);
                }
            }
            in.expectEnd();
            all.sort(Comparator.comparingInt(Traced::pass).thenComparingInt(Traced::epoch));
            return all;
        } catch (RuntimeException e) {
            CleanroomLog.boot().warn("Nothing is defined ahead, because the load trace couldn't be read", e);
            return List.of();
        }
    }

    private record Traced(String name, int epoch, int pass) implements Named { }

}
