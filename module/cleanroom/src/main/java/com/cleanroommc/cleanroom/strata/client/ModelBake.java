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

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.apache.commons.lang3.function.FailableFunction;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraftforge.client.model.IModel;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * The parallel half of {@code ModelLoader.setupModelRegistry}'s bake.
 * <p>
 * Each distinct model bakes on its own, so threads claim batches in order and write each result at the model's index.
 * A model that reaches a class on the lock list bakes one at a time with the other locked models. A model that
 * reaches a class on the client list bakes on the client thread. The client thread bakes alongside the workers and
 * reports every model as it finishes.
 * <p>
 * The caller sizes the threads by core count. While the heap stays above {@code cleanroom.models.heapLimit} of its
 * maximum after a collection, 0.8 by default, workers wait and only the client thread bakes, so fewer bakes hold
 * transient quads at once.
 */
public final class ModelBake {

    private static final int BATCH = 32;
    private static final long PRESSURE_WAIT = 10_000_000;
    private static final List<MemoryPoolMXBean> HEAP_POOLS = ManagementFactory.getMemoryPoolMXBeans()
            .stream()
            .filter(pool -> pool.getType() == MemoryType.HEAP)
            .toList();
    private static final long HEAP_LIMIT = (long) (Runtime.getRuntime().maxMemory()
            * Double.parseDouble(System.getProperty("cleanroom.models.heapLimit", "0.8")));

    /**
     * Models whose bake writes state that other bakes share. {@code cleanroom.models.lock} adds class names.
     */
    private static final Set<String> LOCKED = names("cleanroom.models.lock", "team.chisel.ctm.client.model.ModelCTM",
            // Swaps ModelLoader's face bakery for one holding its lightmap faces while it bakes
            "appeng.client.render.model.UVLModelLoader$UVLModelWrapper",
            // Fills the crate quads all crates start from
            "forestry.storage.models.ModelCrate",
            // Bakes the parts of every state on the first bake, and marks them baked before they are
            "mods.railcraft.client.render.models.resource.ActuatorModel",
            // Fills the book models its bookshelves share
            "electroblob.wizardry.client.model.ModelBookshelf",
            // Fills the word models all cards and blocks share
            "quaternary.incorporeal.feature.cygnusnetwork.client.model.CygnusWordModel",
            // Marks its shared submodels baked before they are
            "com.tom.core.model.ModelHidden",
            // Finds its shared parts by the first ones it sets
            "dmfmm.catwalks.client.LadderModelLoader$LadderModelWrapper");
    /**
     * Models whose bake needs the client thread, such as GL calls. {@code cleanroom.models.client} adds class names.
     */
    private static final Set<String> CLIENT = names("cleanroom.models.client");

    private static final ClassValue<Lane> LANES = new ClassValue<>() {

        @Override
        protected Lane computeValue(Class<?> type) {
            String name = type.getName();
            if (CLIENT.contains(name)) {
                return Lane.CLIENT;
            }
            return LOCKED.contains(name) ? Lane.LOCKED : Lane.FREE;
        }

    };

    private final IModel[] models;
    private final FailableFunction<IModel, IBakedModel, Exception> baker;
    private final Function<IModel, Collection<IModel>> children;
    private final Baked baked;
    private final AtomicInteger cursor = new AtomicInteger();
    private final AtomicInteger waits = new AtomicInteger();
    // Client models may reach a locked class too, so both bake under this
    private final ReentrantLock lock = new ReentrantLock();
    private final Queue<Integer> lockedModels = new ConcurrentLinkedQueue<>();
    private final Queue<Integer> clientModels = new ConcurrentLinkedQueue<>();
    // Indices in the order they finished, each stored plus one so zero means not yet written
    private final AtomicIntegerArray finished;
    private final AtomicInteger finishedCount = new AtomicInteger();
    private final AtomicReference<Error> fatal = new AtomicReference<>();

    Function<Class<?>, Lane> lanes = LANES::get;
    BooleanSupplier pressured = ModelBake::heapPressured;

    // Set before the executor closes, so workers waiting out heap pressure stop instead of blocking the close
    private volatile boolean cancelled;
    private int reported;

    /**
     * @param models   the distinct models, in the order failures are reported
     * @param baker    bakes one model as {@code setupModelRegistry} does
     * @param children the models a model bakes in its own bake
     */
    public ModelBake(IModel[] models, FailableFunction<IModel, IBakedModel, Exception> baker,
            Function<IModel, Collection<IModel>> children) {
        this.models = models;
        this.baker = baker;
        this.children = children;
        this.baked = new Baked(new IBakedModel[models.length], new Exception[models.length]);
        this.finished = new AtomicIntegerArray(models.length);
    }

    static Set<String> names(String property, String... defaults) {
        Set<String> names = new HashSet<>(Arrays.asList(defaults));
        String extra = System.getProperty(property, "");
        for (String name : extra.split(",")) {
            if (!name.isBlank()) {
                names.add(name.strip());
            }
        }
        return Set.copyOf(names);
    }

    /**
     * Whether the heap the last collection left behind is above {@link #HEAP_LIMIT}.
     */
    private static boolean heapPressured() {
        long used = 0;
        for (MemoryPoolMXBean pool : HEAP_POOLS) {
            MemoryUsage usage = pool.getCollectionUsage();
            if (usage != null) {
                used += usage.getUsed();
            }
        }
        return used > HEAP_LIMIT;
    }

    /**
     * Bakes every model on {@code threads} threads, the calling one included. One thread bakes them in order.
     *
     * @param step called on the calling thread with the index of each model once it is baked
     * @param idle called on the calling thread while it waits on the workers
     */
    public Baked run(int threads, IntConsumer step, Runnable idle) {
        if (threads <= 1) {
            for (int i = 0; i < models.length; i++) {
                bake(i);
                step.accept(i);
            }
            return baked;
        }
        // Workers start from this thread, so they inherit its context class loader, which mods' bakes may use
        try (ExecutorService executor = Parallelism.pool("cleanroom-strata-bake", threads - 1)) {
            try {
                for (int i = 1; i < threads; i++) {
                    executor.execute(this::work);
                }
                while (fatal.get() == null && reported < models.length) {
                    boolean baking = bakeClientModels() | bakeBatch();
                    if (!baking) {
                        LockSupport.parkNanos(500_000);
                        idle.run();
                    }
                    report(step);
                }
            } finally {
                cancelled = true;
            }
        }
        if (waits.get() > 0) {
            CleanroomLog.strata()
                    .info("Bake workers waited {} ms in all, since the heap stayed above {} MB after collections",
                            waits.get() * PRESSURE_WAIT / 1_000_000, HEAP_LIMIT / (1024 * 1024));
        }
        Error error = fatal.get();
        if (error != null) {
            throw error;
        }
        return baked;
    }

    private void bake(int i) {
        try {
            baked.models[i] = baker.apply(models[i]);
        } catch (Exception e) {
            baked.failures[i] = e;
        }
    }

    private Lane laneChildren(Lane lane, Collection<IModel> kids, ObjSet<IModel> seen) {
        for (IModel child : kids) {
            if (!seen.add(child)) {
                continue;
            }
            Lane reached = lane(child, seen);
            if (reached == Lane.CLIENT) {
                return Lane.CLIENT;
            }
            if (reached == Lane.LOCKED) {
                lane = Lane.LOCKED;
            }
        }
        return lane;
    }

    private Lane lane(IModel model, ObjSet<IModel> seen) {
        Lane lane = lanes.apply(model.getClass());
        if (lane == Lane.CLIENT) {
            return Lane.CLIENT;
        }
        Collection<IModel> kids = children.apply(model);
        return kids.isEmpty() ? lane : laneChildren(lane, kids, seen);
    }

    /**
     * @return the model's lane, or null once a failure while walking its children has finished it
     */
    private @Nullable Lane lane(int i) {
        try {
            IModel model = models[i];
            Lane lane = lanes.apply(model.getClass());
            if (lane == Lane.CLIENT) {
                return Lane.CLIENT;
            }
            Collection<IModel> kids = children.apply(model);
            if (kids.isEmpty()) {
                return lane;
            }
            ObjSet<IModel> seen = ObjSet.identity();
            seen.add(model);
            return laneChildren(lane, kids, seen);
        } catch (Exception e) {
            baked.failures[i] = e;
            finished.set(finishedCount.getAndIncrement(), i + 1);
        } catch (Error e) {
            fatal.compareAndSet(null, e);
        }
        return null;
    }

    private void work() {
        while (fatal.get() == null && !cancelled) {
            // The client thread never waits here, so the bake goes on while the heap is full
            if (cursor.get() < models.length && pressured.getAsBoolean()) {
                waits.incrementAndGet();
                LockSupport.parkNanos(PRESSURE_WAIT);
                continue;
            }
            if (!bakeBatch()) {
                return;
            }
        }
    }

    /**
     * Each thread sorts the models it claims, so no thread walks every model before the others start.
     */
    private boolean bakeBatch() {
        int start = cursor.getAndAdd(BATCH);
        if (start >= models.length) {
            return false;
        }
        int end = Math.min(start + BATCH, models.length);
        for (int i = start; i < end && fatal.get() == null && !cancelled; i++) {
            Lane lane = lane(i);
            if (lane == null) {
                continue;
            }
            if (lane == Lane.FREE) {
                bakeOne(i);
            } else if (lane == Lane.LOCKED) {
                lockedModels.add(i);
                bakeLockedModels();
            } else {
                clientModels.add(i);
            }
        }
        return true;
    }

    /**
     * Whoever holds the lock bakes every queued locked model, so no thread waits on it. A model queued while the
     * lock is held is seen by the holder's check after it unlocks.
     */
    private void bakeLockedModels() {
        while (fatal.get() == null && !lockedModels.isEmpty() && lock.tryLock()) {
            try {
                Integer i;
                while (fatal.get() == null && (i = lockedModels.poll()) != null) {
                    bakeOne(i);
                }
            } finally {
                lock.unlock();
            }
        }
    }

    private boolean bakeClientModels() {
        if (clientModels.isEmpty() || !lock.tryLock()) {
            return false;
        }
        try {
            AsyncModelLoad.onClient(() -> {
                Integer i;
                while (fatal.get() == null && (i = clientModels.poll()) != null) {
                    bakeOne(i);
                }
            });
        } finally {
            lock.unlock();
        }
        bakeLockedModels();
        return true;
    }

    private void bakeOne(int i) {
        try {
            bake(i);
        } catch (Error e) {
            fatal.compareAndSet(null, e);
            return;
        }
        finished.set(finishedCount.getAndIncrement(), i + 1);
    }

    private void report(IntConsumer step) {
        int index;
        while (reported < models.length && (index = finished.get(reported)) != 0) {
            reported++;
            step.accept(index - 1);
        }
    }

    enum Lane {

        FREE,
        LOCKED,
        CLIENT

    }

    /**
     * Each model's bake, at the model's index.
     *
     * @param models   per index, the baked model, or null where it failed
     * @param failures per index, the exception the bake threw
     */
    public record Baked(IBakedModel[] models, Exception[] failures) { }

}
