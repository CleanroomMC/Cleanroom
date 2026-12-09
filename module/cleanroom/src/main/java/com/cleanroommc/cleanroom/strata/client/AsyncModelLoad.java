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
import com.cleanroommc.cleanroom.mod.ModHandle;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import zone.rong.imaginebreaker.Index;

import com.google.common.base.Throwables;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemModelMesher;
import net.minecraft.client.renderer.block.model.ModelManager;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.common.FMLCommonHandler;
import org.lwjgl.sdl.SDLVideo;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The client's first model and sprite load, which runs on its own thread beside mods' init, IMC and postInit, and ends
 * before the {@code loaded} milestone.
 * <p>
 * The load thread stands in for the client thread, so mods' model loaders, state mappers and sprite loaders run on it.
 * Events and GL calls from it or its workers go back to the client thread as steps, which it runs before each mod's
 * handler and while it waits. A client-thread read of models or sprites waits for the whole load. Resource reload
 * listeners registered while it runs get their first reload once it ends.
 * <p>
 * {@code -Dcleanroom.assets.overlap=false} loads on the client thread, as vanilla does.
 */
public final class AsyncModelLoad {

    private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("cleanroom.assets.overlap"));
    private static final BlockingQueue<Runnable> STEPS = new LinkedBlockingQueue<>();
    /**
     * Client thread only
     */
    private static final List<IResourceManagerReloadListener> DEFERRED = new ArrayList<>();
    /**
     * Client thread only, the meshers built while the load runs
     */
    private static final List<ItemModelMesher> LATE_MESHERS = new ArrayList<>();
    /**
     * The custom item models the load set
     */
    private static final Queue<Consumer<ItemModelMesher>> LATE_ITEMS = new ConcurrentLinkedQueue<>();

    /**
     * Client thread only
     */
    private static boolean started;
    /**
     * Written by the client thread only
     */
    private static volatile boolean pending;
    /**
     * Client thread only
     */
    private static boolean stepping;
    /**
     * Client thread only, whether {@code TextureStitchEvent.Pre} ran for the atlas the load stitches
     */
    private static boolean spritesRegistered;
    /**
     * Client thread only
     */
    private static long startedAt;
    /**
     * Client thread only
     */
    private static @Nullable Runnable reloadAfter;
    private static volatile @Nullable Thread client;
    private static volatile int maxTextureSize;
    private static volatile @Nullable TextureMap atlas;

    private AsyncModelLoad() { }

    /**
     * {@code SimpleReloadableResourceManager.registerReloadListener}, after it added the listener.
     *
     * @return true when the listener's first reload runs later, so the caller skips it
     */
    public static boolean register(IResourceManagerReloadListener listener, IResourceManager manager) {
        if (pending) {
            if (stepping || Thread.currentThread() != client) {
                return false;
            }
            DEFERRED.add(listener);
            return true;
        }
        if (started || !(listener instanceof ModelManager) || !enabled() || FMLClientHandler.instance().hasError()) {
            return false;
        }
        atlas = ((ModelManager) listener).getTextureMap();
        maxTextureSize = Minecraft.getGLMaximumTextureSize();
        // Its static init makes the missing texture through GL
        Index.get().ensureInitialized(TextureUtil.class);
        start(() -> listener.onResourceManagerReload(manager), manager);
        return true;
    }

    /**
     * Runs {@code step} on the client thread when the load thread or one of its workers calls, else on the caller.
     */
    public static void onClient(Runnable step) {
        if (!onLoader()) {
            step.run();
            return;
        }
        FutureTask<Void> task = new FutureTask<>(step, null);
        STEPS.add(task);
        // The load may have ended since the check, and then nothing drains the queue again
        if (!pending && STEPS.remove(task)) {
            task.run();
        }
        try {
            task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the client thread", e);
        } catch (ExecutionException e) {
            Throwables.throwIfUnchecked(e.getCause());
            throw new IllegalStateException(e.getCause());
        }
    }

    /**
     * {@code TextureManager.loadTexture}, which makes a GL texture. Mods' sprite loaders call it while the load thread
     * stitches, so it runs on the client thread then.
     * <p>
     * A thread with a GL context of its own, such as the splash's, loads it itself. The client thread may be waiting for
     * that thread to give its context back.
     * <p>
     * An atlas of a mod's own, which init loads, waits for {@code TextureStitchEvent.Pre}. Mods such as HEI register its
     * sprites there, and Forge posts it before init.
     *
     * @return null when the caller loads the texture itself
     */
    public static @Nullable Boolean loadTexture(TextureManager textures, ResourceLocation location,
            ITextureObject texture) {
        if (!onLoader() || SDLVideo.SDL_GL_GetCurrentContext() != 0L) {
            if (pending && !stepping && texture instanceof TextureMap && texture != atlas) {
                await(() -> spritesRegistered);
            }
            return null;
        }
        boolean[] loaded = new boolean[1];
        onClient(() -> loaded[0] = textures.loadTexture(location, texture));
        return loaded[0];
    }

    /**
     * {@code ForgeHooksClient.onTextureStitchedPre}, after its handlers ran.
     */
    public static void registeredSprites(TextureMap map) {
        if (map == atlas) {
            spritesRegistered = true;
        }
    }

    /**
     * {@code ModelLoader.onRegisterItems}, from each {@code RenderItem}'s constructor. Vanilla builds the client's after
     * the first load, so a mesher built while this load runs still gets what the load itself sets.
     */
    public static void registeredItems(ItemModelMesher mesher) {
        if (pending && Thread.currentThread() == client) {
            LATE_MESHERS.add(mesher);
        }
    }

    /**
     * A custom item model. One the load sets, such as in {@code ModelBakeEvent}, also goes to the meshers built while it
     * runs. One a mod's init sets is too late for the client's mesher, as it is when the load runs before init.
     */
    public static void customItem(Consumer<ItemModelMesher> registration) {
        if (pending && (stepping || Thread.currentThread() != client)) {
            LATE_ITEMS.add(registration);
        }
    }

    /**
     * {@code Minecraft.getGLMaximumTextureSize}, which asks GL, so the load thread and its workers take the client
     * thread's answer.
     */
    public static int maxTextureSize() {
        return onLoader() ? maxTextureSize : Minecraft.getGLMaximumTextureSize();
    }

    /**
     * Whether the caller is the load thread or any other thread beside the client thread while the load runs, such as
     * a worker that reads models, stitches or bakes. None of them may touch the window or GL.
     */
    public static boolean onLoader() {
        return pending && Thread.currentThread() != client;
    }

    /**
     * Whether the first load still runs. The client thread's answer is exact.
     */
    public static boolean pending() {
        return pending;
    }

    /**
     * A read of models. On the client thread while the load runs, it waits for the whole load.
     *
     * @param what names the read for the log, such as a method
     * @param key  the location or name read, or null
     */
    public static void read(String what, @Nullable Object key) {
        if (pending && !stepping && Thread.currentThread() == client) {
            waitFor(what, key);
        }
    }

    /**
     * {@link #read(String, Object)} of a sprite, which waits only for the atlas the load stitches.
     */
    public static void read(TextureMap map, String what, @Nullable Object key) {
        if (map == atlas && pending && !stepping && Thread.currentThread() == client) {
            waitFor(what, key);
        }
    }

    /**
     * {@code reloadResources}. A reload a step asks for, such as from a {@code ModelBakeEvent} handler, runs once the
     * load ends, since the load thread still uses the models and the step can't wait for it.
     *
     * @return true when the reload runs later, so the caller skips it
     */
    public static boolean reload(Runnable reload) {
        if (pending && stepping && Thread.currentThread() == client) {
            CleanroomLog.strata()
                    .warn("A resource reload was asked for while models and sprites load, so it runs once they have");
            reloadAfter = reload;
            return true;
        }
        read("reloadResources", null);
        return false;
    }

    /**
     * Before the {@code loaded} milestone.
     */
    public static void join() {
        if (pending && Thread.currentThread() == client) {
            long waiting = System.nanoTime();
            await();
            CleanroomLog.strata()
                    .info("Waited {} ms at load complete for models and sprites",
                            (System.nanoTime() - waiting) / 1_000_000);
        }
    }

    static boolean enabled() {
        return ENABLED && !Parallelism.serial();
    }

    static void start(Runnable load, IResourceManager manager) {
        started = true;
        startedAt = System.nanoTime();
        Thread caller = Thread.currentThread();
        client = caller;
        pending = true;
        ForgeLifecycle.beforeEachUnit(AsyncModelLoad::drain);
        Thread thread = Thread.ofPlatform().name("cleanroom-strata-model-load-0").daemon().unstarted(() -> {
            Throwable failure = null;
            try {
                load.run();
            } catch (Throwable t) {
                failure = t;
            }
            Throwable failed = failure;
            long loaded = System.nanoTime();
            STEPS.add(() -> finish(manager, failed, loaded));
        });
        // Mods' loaders run on it, and may load classes or resources through it
        thread.setContextClassLoader(caller.getContextClassLoader());
        thread.start();
    }

    /**
     * Runs steps on the client thread until the load ends.
     */
    static void await() {
        await(() -> false);
    }

    /**
     * Runs steps on the client thread until {@code done} holds or the load ends.
     */
    private static void await(BooleanSupplier done) {
        while (pending && !done.getAsBoolean()) {
            Runnable step;
            try {
                step = STEPS.poll(10, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for models and sprites", e);
            }
            if (step != null) {
                step(step);
            } else {
                FMLCommonHandler.instance().processWindowMessages();
            }
        }
    }

    /**
     * Forgets a finished load, for tests.
     */
    static void reset() {
        started = false;
        pending = false;
        stepping = false;
        spritesRegistered = false;
        client = null;
        atlas = null;
        reloadAfter = null;
        maxTextureSize = 0;
        STEPS.clear();
        DEFERRED.clear();
        LATE_MESHERS.clear();
        LATE_ITEMS.clear();
    }

    /**
     * Runs the steps the load thread handed over, on the client thread.
     */
    private static void drain() {
        if (!pending || stepping || Thread.currentThread() != client) {
            return;
        }
        Runnable step;
        while (pending && (step = STEPS.poll()) != null) {
            step(step);
        }
    }

    private static void waitFor(String what, @Nullable Object key) {
        ModHandle mod = Mods.active();
        // The first frame outside the game and loader names the mod's code, otherwise the hooked method's caller
        String caller = StackWalker.getInstance().walk(frames -> {
            List<StackWalker.StackFrame> callers = frames.skip(3).limit(64).toList();
            return callers.stream()
                    .filter(frame -> !frame.getClassName().startsWith("net.minecraft")
                            && !frame.getClassName().startsWith("com.cleanroommc."))
                    .findFirst()
                    .or(() -> callers.stream().findFirst())
                    .map(frame -> frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber())
                    .orElse("?");
        });
        CleanroomLog.strata()
                .warn("{} read {}({}) from {} before models and sprites loaded, so the client thread waits for them",
                        mod == null ? "Minecraft" : "Mod '" + mod + "'", what, key, caller);
        CleanroomLog.strata().debug("This call waits for the initial model load", new Throwable());
        await();
    }

    private static void step(Runnable step) {
        stepping = true;
        try {
            step.run();
        } finally {
            stepping = false;
        }
    }

    private static void finish(IResourceManager manager, @Nullable Throwable failure, long loaded) {
        pending = false;
        atlas = null;
        ForgeLifecycle.beforeEachUnit(null);
        long now = System.nanoTime();
        CleanroomLog.strata()
                .info("Models and sprites loaded in {} ms beside mods, and the client thread took them {} ms later",
                        (loaded - startedAt) / 1_000_000, (now - loaded) / 1_000_000);
        List<IResourceManagerReloadListener> listeners = List.copyOf(DEFERRED);
        DEFERRED.clear();
        Runnable reload = reloadAfter;
        reloadAfter = null;
        try {
            if (failure instanceof Error error) {
                throw error;
            }
            // Thrown before whichever mod's turn comes next, which didn't cause it
            if (failure != null) {
                throw new IllegalStateException("Models and sprites failed to load on cleanroom-strata-model-load-0",
                        failure);
            }
            LATE_MESHERS.forEach(mesher -> LATE_ITEMS.forEach(item -> item.accept(mesher)));
        } finally {
            LATE_MESHERS.clear();
            LATE_ITEMS.clear();
        }
        // Steps another thread added as the load ended
        for (Runnable step; (step = STEPS.poll()) != null;) {
            step.run();
        }
        for (IResourceManagerReloadListener listener : listeners) {
            listener.onResourceManagerReload(manager);
        }
        if (reload != null) {
            reload.run();
        }
    }

}
