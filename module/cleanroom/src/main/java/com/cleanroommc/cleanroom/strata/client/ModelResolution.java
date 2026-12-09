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
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.cleanroom.util.Sneaky;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.common.base.Throwables;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.ICustomModelLoader;
import net.minecraftforge.client.model.IModel;
import net.minecraftforge.client.model.ModelLoaderRegistry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * Model loading on several threads. Each model loads once, and every thread asking for it while it loads waits for
 * that load. A load that waits on itself, through any number of threads, fails with the chain of models that formed
 * the loop.
 * <p>
 * Model loaders run on any thread during a {@linkplain #run parallel load}, except listed unsafe ones, which run on
 * the client thread. The client thread runs them whenever it waits, so a worker waiting on one never waits on a client
 * thread that waits on it. {@code cleanroom.models.loaders.guarded} adds loader class names to the list.
 */
public final class ModelResolution {

    private static final Map<String, String> MARKERS = Map.of("appeng.client.render.model.UVLModelLoader",
            "ae2_uvl_marker", "team.chisel.ctm.client.model.parsing.ModelLoaderCTM", "ctm_version");

    /**
     * Loaders that are unsafe to run on several threads, or that run other mods' code while loading.
     */
    private static final Set<String> GUARDED_LOADERS = ModelBake.names("cleanroom.models.loaders.guarded",
            "blusunrize.immersiveengineering.client.models.obj.IEOBJLoader", "c4.conarm.client.utils.ArmorModelLoader",
            "cd4017be.lib.render.SpecialModelLoader",
            "codechicken.lib.model.loader.blockstate.CCBlockStateLoader$VariantLoader",
            "com.gamefantom.mangakacraft.LegacyObjLoader", "com.gamefantom.sincity.client.LegacyModels",
            "com.github.atomicblom.projecttable.client.opengex.OpenGEXModelLoader",
            "com.github.atomicblom.weirdinggadget.client.opengex.OpenGEXModelLoader",
            "com.hbm.main.client.DynamicPlaceholderModelLoader",
            "com.ldtteam.armory.client.model.loaders.AnvilModelLoader",
            "com.ldtteam.armory.client.model.loaders.ArmorComponentModelLoader",
            "com.ldtteam.armory.client.model.loaders.HeatedItemModelLoader",
            "com.ldtteam.armory.client.model.loaders.MaterializedBlockModelLoader",
            "com.ldtteam.armory.client.model.loaders.MaterializedItemModelLoader",
            "com.ldtteam.armory.client.model.loaders.MultiLayeredArmorModelLoader",
            "com.mcfoxes.vehicles.client.ObjBlockModels", "com.michaelsebero.portium.client.ModernModels",
            "com.mjr.mjrlegendslib.client.model.OBJLoaderCustom", "com.nokhxyr.mostlight.client.LampModelLoaders",
            "com.pixelmonmod.pixelmon.client.models.smd.ValveStudioModelLoader",
            "com.srpcotesia.client.model.block.loader.ModelParaBushLoader",
            "com.srpcotesia.client.model.item.loader.CrescentBladeModelLoader",
            "com.stevekung.moreplanets.client.renderer.OBJLoaderMP", "com.wynprice.brl.addons.tblloader.TBLModelLoader",
            "com.wynprice.tblloader.TBLModelLoader", "de.sanandrew.mods.sanlib.client.model.EmissiveModelLoader",
            "dmfmm.catwalks.client.LadderModelLoader", "dmfmm.starvationahoy.client.OBJLoaderz",
            "dmfmm.starvationahoy.crops.modelbake.DirtyItemSmartModel$Loader",
            "elec332.core.client.model.loading.handler.BlockVariantModelHandler$ModelLoader",
            "fathertoast.deadlyworld.client.ModelLoaderDeadlySilverfish",
            "forestry.arboriculture.models.WoodModelLoader",
            "fr.dynamx.client.renders.model.renderer.DxItemModelLoader", "fr.militario.spacex.sides.SpaceXOBJLoader",
            "funwayguy.bdsandm.client.obj.OBJLoaderColored",
            "io.github.phantamanta44.libnine.client.model.ParameterizedItemModelLoader",
            "io.github.phantamanta44.libnine.client.model.SumItemModel$Loader",
            "jbredwards.njarm.client.item.ModelChestBoat$Loader",
            "jbredwards.njarm.client.item.ModelOverlayedBlock$Loader", "lance5057.tDefense.core.library.TDModelLoader",
            "library.common.BakedModelLoader",
            "logisticspipes.renderer.newpipe.LogisticsNewPipeModel$LogisticsNewPipeModelLoader",
            "lucraft.mods.heroesexpansion.client.models.TintedOBJLoader",
            "me.creepinson.creepinoutils.util.client.gl.AnimatedOBJLoader",
            "me.desht.pneumaticcraft.client.model.TintedOBJLoader", "mekanism.client.render.obj.MekanismOBJLoader",
            "micdoodle8.mods.galacticraft.core.client.model.OBJLoaderGC",
            "mustapelto.deepmoblearning.client.models.ModelDataModel$LoaderDataModel",
            "mustapelto.deepmoblearning.client.models.ModelLivingMatter$LoaderLivingMatter",
            "mustapelto.deepmoblearning.client.models.ModelPristineMatter$LoaderPristineMatter",
            "net.dark_roleplay.library.experimental.connected_model.ConnectedModelLoader",
            "net.dark_roleplay.medieval.objects.blocks.building.dry_clay.ModelLoaderHangingBridge",
            "net.dark_roleplay.medieval.objects.blocks.building.timbered_clay.ModelLoaderTimberedClay",
            "net.dark_roleplay.medieval.objects.blocks.decoration.rope_fence.ModelLoaderRopeFence",
            "net.fexcraft.lib.mc.render.FCLBlockModelLoader", "net.fexcraft.mod.fvtm.render.block.FvtmBlockModelLoader",
            "net.fexcraft.mod.fvtm.render.block.RoadLinesModelLoader",
            "net.machinemuse.numina.client.model.obj.MuseOBJLoader",
            "net.rom.exoplanets.internal.client.ExoModelLoader",
            "net.slimevoid.dynamictransport.client.renderer.BackedModelLoader",
            "quaternary.incorporeal.feature.cygnusnetwork.client.model.CygnusWordModelLoader",
            "rikka.librikka.model.loader.AdvancedModelLoader", "scud.Load.OBJLoaderCustom",
            "shetiphian.core.forgefixes.OBJLoader", "slimeknights.tconstruct.library.client.model.MaterialModelLoader",
            "slimeknights.tconstruct.library.client.model.ModifierModelLoader",
            "slimeknights.tconstruct.library.client.model.ToolModelLoader",
            "team.chisel.ctm.client.model.parsing.ModelLoaderCTM",
            "thebetweenlands.client.render.model.loader.CustomModelLoader", "troh_library.common.BakedModelLoader",
            "xy177.farmersfuturedelight.client.model.ModernSpawnEggModel$OptionalLoader");

    private static final Obj2ObjMap<Object, Loading> LOADING = Obj2ObjMap.concurrent();
    private static final ThreadLocal<Waiter> WAITERS = ThreadLocal.withInitial(() -> new Waiter(Thread.currentThread()));

    private static volatile @Nullable Run active;
    // Replaced whole to drop every thread's cached file read at once
    private static volatile ThreadLocal<@Nullable CachedRead> lastRead = new ThreadLocal<>();

    private ModelResolution() { }

    /**
     * Whether a parallel load runs, so {@code ModelLoaderRegistry} takes no global lock.
     */
    public static boolean parallel() {
        return active != null;
    }

    /**
     * Loads {@code key} once. A thread asking while it loads waits for the same result.
     *
     * @param load      loads it and makes it visible to later lookups before returning
     * @param published runs on the loading thread once waiters have the result, for loads that may ask for it again
     */
    public static <V> V resolve(Object key, Callable<V> load, Consumer<V> published) throws Exception {
        Waiter me = WAITERS.get();
        Loading mine = new Loading(key, me);
        Loading existing = LOADING.putIfAbsent(key, mine);
        if (existing != null) {
            @SuppressWarnings("unchecked") V value = (V) me.await(existing);
            return value;
        }
        me.push(key);
        V value;
        try {
            value = load.call();
        } catch (Throwable t) {
            LOADING.asMap().remove(key, mine);
            mine.result.completeExceptionally(t);
            throw t;
        } finally {
            me.pop();
        }
        LOADING.asMap().remove(key, mine);
        mine.result.complete(value);
        published.accept(value);
        return value;
    }

    /**
     * Runs {@code call} on the client thread when a parallel load runs, else on the caller.
     */
    public static <V> V onClient(Callable<V> call) throws Exception {
        Run run = active;
        if (run == null || Thread.currentThread() == run.client.thread) {
            return call.call();
        }
        Handoff handoff = new Handoff(call);
        @SuppressWarnings("unchecked") V value = (V) WAITERS.get().await(handoff, run);
        return value;
    }

    /**
     * {@linkplain #guard Guards} a mod's loader if needed. Loaders that scan every model for a marker share one file
     * read.
     */
    public static ICustomModelLoader wrap(ICustomModelLoader loader, Supplier<IResourceManager> manager) {
        String marker = MARKERS.get(loader.getClass().getName());
        ICustomModelLoader guarded = guard(loader);
        return marker == null ? guarded : new Marked(guarded, marker, manager);
    }

    /**
     * Drops cached marker-scan reads, before models load from new packs and once they have.
     */
    public static void forget() {
        lastRead = new ThreadLocal<>();
    }

    /**
     * Wraps a mod's loader so a parallel load runs its {@code loadModel} on the client thread and its {@code accepts}
     * under a lock per loader, if the loader is listed as unsafe and no patch made it safe.
     */
    public static ICustomModelLoader guard(ICustomModelLoader loader) {
        return !(loader instanceof ParallelModelLoader) && GUARDED_LOADERS.contains(loader.getClass().getName())
                ? new Guarded(loader)
                : loader;
    }

    /**
     * Runs {@code count} tasks over {@code workers} threads beside the calling one, which becomes the client thread.
     *
     * @param step called on the calling thread with each task's index once it finished
     * @param idle called on the calling thread while it waits
     */
    public static void run(int count, int workers, IntConsumer task, IntConsumer step, Runnable idle) {
        if (workers <= 0 || count <= 1) {
            for (int i = 0; i < count; i++) {
                task.accept(i);
                step.accept(i);
            }
            return;
        }
        if (active != null) {
            throw new IllegalStateException("A parallel model load already runs");
        }
        Run run = new Run(WAITERS.get(), count, workers, task);
        active = run;
        try (ExecutorService executor = Parallelism.pool("cleanroom-strata-models", workers)) {
            for (int i = 0; i < workers; i++) {
                executor.execute(run::work);
            }
            try {
                run.drive(step, idle);
            } catch (Throwable t) {
                // Closing the pool waits for workers, which may wait on this thread
                run.cancel(t);
                throw t;
            }
        } finally {
            active = null;
        }
        Throwable failure = run.failure.get();
        if (failure != null) {
            Throwables.throwIfUnchecked(failure);
            throw new IllegalStateException(failure);
        }
    }

    private static String markerText(IResourceManager manager, Namespaced location) {
        ThreadLocal<@Nullable CachedRead> holder = lastRead;
        CachedRead read = holder.get();
        if (read != null && read.location == location) {
            return read.text;
        }
        String path = location.path();
        ResourceLocation file = new ResourceLocation(location.namespace(),
                "models/" + (path.startsWith("models/") ? path.substring("models/".length()) : path) + ".json");
        String text = "";
        StrataResourceManager strata = StrataResourceManager.of(manager);
        if (strata == null || strata.has(file)) {
            try (IResource resource = manager.getResource(file)) {
                text = new String(resource.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            } catch (IOException ignored) { }
        }
        holder.set(new CachedRead(location, text));
        return text;
    }

    private static Object join(CompletableFuture<?> result) throws Exception {
        try {
            return result.get();
        } catch (ExecutionException e) {
            throw Sneaky.<Exception>rethrow(e.getCause());
        }
    }

    /**
     * One key while it loads, and the thread loading it.
     */
    private record Loading(Object key, Waiter owner, CompletableFuture<Object> result) {

        Loading(Object key, Waiter owner) {
            this(key, owner, new CompletableFuture<>());
        }

    }

    /**
     * A call a worker handed to the client thread.
     */
    private static final class Handoff implements Runnable {

        final Callable<?> call;
        final CompletableFuture<Object> result = new CompletableFuture<>();
        final AtomicBoolean claimed = new AtomicBoolean();

        Handoff(Callable<?> call) {
            this.call = call;
        }

        @Override
        public void run() {
            try {
                result.complete(call.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        }

    }

    /**
     * A thread's place in the wait graph: what it loads, and the load or handoff it waits on.
     */
    private static final class Waiter {

        final Thread thread;
        // Guarded by this, since other threads read it to name a loop
        private final List<Object> stack = new ArrayList<>();

        volatile @Nullable Object waitingOn;

        Waiter(Thread thread) {
            this.thread = thread;
        }

        synchronized void push(Object key) {
            stack.add(key);
        }

        synchronized void pop() {
            stack.removeLast();
        }

        /**
         * What this thread loads, from {@code key} on.
         */
        synchronized List<Object> from(Object key) {
            int from = stack.indexOf(key);
            return from < 0 ? List.of(key) : List.copyOf(stack.subList(from, stack.size()));
        }

        Object await(Loading loading) throws Exception {
            Object outer = waitingOn;
            waitingOn = loading;
            try {
                List<Object> cycle = cycle(loading);
                if (cycle != null) {
                    throw new ModelLoaderRegistry.LoaderException("circular model dependencies, stack: " + cycle);
                }
                Run run = active;
                if (run == null || run.client != this) {
                    return join(loading.result);
                }
                while (!loading.result.isDone()) {
                    if (!run.helpChain(loading)) {
                        run.waitBriefly(loading.result);
                    }
                }
                return join(loading.result);
            } finally {
                waitingOn = outer;
            }
        }

        Object await(Handoff handoff, Run run) throws Exception {
            Object outer = waitingOn;
            waitingOn = handoff;
            try {
                run.hand(handoff);
                return join(handoff.result);
            } finally {
                waitingOn = outer;
            }
        }

        /**
         * Walks from {@code loading}'s owner along what each thread waits on.
         *
         * @return the keys forming a loop back to this thread, or null when the walk ends elsewhere
         */
        private @Nullable List<Object> cycle(Loading loading) {
            List<Loading> loads = new ArrayList<>();
            ObjSet<Waiter> seen = ObjSet.identity();
            Run run = active;
            Object waited = loading;
            while (true) {
                Waiter owner;
                // A finished load or handoff stays in its waiter's waitingOn until that thread wakes
                if (waited instanceof Loading next && !next.result.isDone()) {
                    loads.add(next);
                    owner = next.owner;
                } else if (waited instanceof Handoff handoff
                        && run != null
                        && handoff.claimed.get()
                        && !handoff.result.isDone()) {
                    owner = run.client;
                } else {
                    // Nothing, a finished wait, or a handoff the client thread runs once it gets to it
                    return null;
                }
                if (owner == this) {
                    break;
                }
                if (!seen.add(owner)) {
                    return null;
                }
                waited = owner.waitingOn;
            }
            List<Object> chain = new ArrayList<>();
            for (Loading load : loads) {
                chain.addAll(load.owner.from(load.key));
            }
            chain.add(loading.key);
            return chain;
        }

    }

    private static final class Run {

        final Waiter client;
        final int count;
        final IntConsumer task;
        final AtomicInteger cursor = new AtomicInteger();
        final Queue<Integer> finished = new ConcurrentLinkedQueue<>();
        final Queue<Handoff> handoffs = new ConcurrentLinkedQueue<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicInteger working;

        private volatile boolean cancelled;

        Run(Waiter client, int count, int workers, IntConsumer task) {
            this.client = client;
            this.count = count;
            this.task = task;
            this.working = new AtomicInteger(workers);
        }

        void work() {
            try {
                while (runTask()) {
                    // Claims the next task
                }
            } finally {
                working.decrementAndGet();
            }
        }

        void hand(Handoff handoff) {
            handoffs.add(handoff);
            if (cancelled) {
                cancelHandoffs();
            }
        }

        /**
         * Stops the workers once the client thread no longer runs their handoffs.
         */
        void cancel(Throwable cause) {
            failure.compareAndSet(null, cause);
            cancelled = true;
            cancelHandoffs();
        }

        /**
         * Runs handoffs first, then tasks, until every worker stopped.
         */
        void drive(IntConsumer step, Runnable idle) {
            while (true) {
                boolean busy = runHandoffs() || runTask();
                Integer i;
                while ((i = finished.poll()) != null) {
                    step.accept(i);
                }
                if (busy) {
                    continue;
                }
                if (working.get() == 0) {
                    while ((i = finished.poll()) != null) {
                        step.accept(i);
                    }
                    return;
                }
                idle.run();
                waitBriefly(null);
            }
        }

        /**
         * Runs the first queued handoff that {@code loading} waits on through its chain of threads.
         */
        boolean helpChain(Loading loading) {
            ObjSet<Waiter> seen = ObjSet.identity();
            Object waited = loading;
            while (waited != null) {
                if (waited instanceof Loading next) {
                    // Threads change what they wait on during the walk, which can look like a loop
                    if (!seen.add(next.owner)) {
                        return false;
                    }
                    waited = next.owner.waitingOn;
                } else if (waited instanceof Handoff handoff) {
                    if (handoff.claimed.compareAndSet(false, true)) {
                        handoff.run();
                        return true;
                    }
                    return false;
                } else {
                    return false;
                }
            }
            return false;
        }

        void waitBriefly(@Nullable CompletableFuture<?> result) {
            try {
                if (result == null) {
                    LockSupport.parkNanos(200_000);
                } else {
                    result.get(200, TimeUnit.MICROSECONDS);
                }
            } catch (TimeoutException | ExecutionException e) {
                // The caller checks
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while loading models", e);
            }
        }

        private void cancelHandoffs() {
            Handoff handoff;
            while ((handoff = handoffs.poll()) != null) {
                handoff.result.completeExceptionally(new CancellationException("The model load stopped"));
            }
        }

        private boolean runTask() {
            if (failure.get() != null) {
                return false;
            }
            int i = cursor.getAndIncrement();
            if (i >= count) {
                return false;
            }
            try {
                task.accept(i);
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
            finished.add(i);
            return true;
        }

        private boolean runHandoffs() {
            boolean ran = false;
            Handoff handoff;
            while ((handoff = handoffs.poll()) != null) {
                if (handoff.claimed.compareAndSet(false, true)) {
                    handoff.run();
                    ran = true;
                }
            }
            return ran;
        }

    }

    private record CachedRead(Namespaced location, String text) { }

    private record Marked(ICustomModelLoader loader, String marker, Supplier<IResourceManager> manager)
            implements ICustomModelLoader {

        @Override
        public boolean accepts(ResourceLocation location) {
            return markerText(manager.get(), location).contains(marker) && loader.accepts(location);
        }

        @Override
        public IModel loadModel(ResourceLocation location) throws Exception {
            return loader.loadModel(location);
        }

        @Override
        public void onResourceManagerReload(IResourceManager manager) {
            forget();
            loader.onResourceManagerReload(manager);
        }

        @Override
        public String toString() {
            return loader.toString();
        }

    }

    record Guarded(ICustomModelLoader loader) implements ICustomModelLoader {

        @Override
        public boolean accepts(ResourceLocation location) {
            synchronized (loader) {
                return loader.accepts(location);
            }
        }

        @Override
        public IModel loadModel(ResourceLocation location) throws Exception {
            return onClient(() -> loader.loadModel(location));
        }

        @Override
        public void onResourceManagerReload(IResourceManager manager) {
            loader.onResourceManagerReload(manager);
        }

        @Override
        public String toString() {
            return loader.toString();
        }

    }

}
