/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.splash.GlSnapshot;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.list.ints.IntList;

import com.google.common.base.Throwables;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Custom Loading Screen's screen, which the splash draws once the mod has loaded a config that works. Until then, and
 * without such a config, Cleanroom's splash shows. {@link CustomLoadingScreenModule} makes the mod call in here.
 */
@SuppressWarnings("unused")
public final class CustomLoadingScreenHooks implements Splash.LoadingScreen {

    private static final String MOD = "CustomLoadingScreen";
    private static final String MANAGER = "ClsManager";
    /**
     * Says that a config is broken. The mod picks it itself when its list of random configs is empty.
     */
    private static final String ERROR_CONFIG = "sample/generic_error";
    /**
     * {@code SingleProgressBarTracker.MAX_PROGRESS}.
     */
    private static final int MAX_PROGRESS = 1 << 20;
    private static final Tessellator TESSELLATOR = new Tessellator(256);
    /**
     * The textures of every font the mod draws with. Only the thread that draws the mod's frames uses it.
     */
    private static final IntList FONT_TEXTURES = IntList.create();

    /**
     * The furthest progress shown. Only the thread that draws the mod's frames uses it, which is the main thread until
     * the handover.
     */
    private static int progress;

    private final MethodHandle render = method(MANAGER, "renderFrame", void.class);
    private final MethodHandle closeFrame = method(MOD, "finish", void.class);
    private final MethodHandle timings = method("progress.SingleProgressBarTracker", "getProgressSections", List.class);
    private final MethodHandle saveTimings = method("progress.LongTermProgressTracker", "save", void.class, List.class);
    private final long frameNanos;

    private CustomLoadingScreenHooks() throws Throwable {
        frameNanos = TimeUnit.SECONDS.toNanos(1) / (int) field(MOD, "fpsLimit", int.class).invokeExact();
    }

    /**
     * The mod's construction event, on the main thread.
     */
    public static void construct() {
        if (!Splash.inWindow()) {
            return;
        }
        String config = null;
        try {
            if (!(boolean) field(MOD, "useCustom", boolean.class).invokeExact()) {
                return;
            }
            config = (String) field(MOD, "customConfigPath", String.class).invokeExact();
            if (config.equals(ERROR_CONFIG) || !load()) {
                CleanroomLog.compatibility()
                        .warn("Custom Loading Screen has no screen for '{}', so Cleanroom's splash stays", config);
                return;
            }
            new CustomLoadingScreenHooks().handOver();
        } catch (Throwable failure) {
            CleanroomLog.compatibility()
                    .warn("Custom Loading Screen can't show '{}', so Cleanroom's splash stays: {}", config,
                            Throwables.getRootCause(failure).toString());
            CleanroomLog.compatibility().debug("Why Custom Loading Screen can't show its screen", failure);
        }
    }

    /**
     * {@code MainSplashRenderer.getTotalTime}, in milliseconds. Configs show it as the time the game has been loading.
     */
    public static long totalTime() {
        return ManagementFactory.getRuntimeMXBean().getUptime();
    }

    /**
     * {@code SingleProgressBarTracker.getProgress}, which never falls behind what the window already showed.
     */
    public static int progress(int loaded) {
        progress = Math.clamp(loaded, progress, MAX_PROGRESS);
        return progress;
    }

    /**
     * {@code TextureUtil.allocateTexture} past {@code GlStateManager}, whose cache is the main thread's.
     */
    public static void allocateTexture(int texture, int width, int height) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, width, height, 0, GL12.GL_BGRA,
                GL12.GL_UNSIGNED_INT_8_8_8_8_REV, (ByteBuffer) null);
    }

    /**
     * Whether the mod may delete the texture at {@code location}. An image it can't find is Minecraft's missing
     * texture.
     */
    public static boolean ownsTexture(TextureManager textures, ResourceLocation location) {
        return textures.getTexture(location) != TextureUtil.MISSING_TEXTURE;
    }

    public static int fontTexture() {
        int texture = GL11.glGenTextures();
        FONT_TEXTURES.add(texture);
        return texture;
    }

    /**
     * Stands in for the shared tessellator, which the main thread draws with.
     */
    public static Tessellator tessellator() {
        return TESSELLATOR;
    }

    private static boolean load() throws Throwable {
        try {
            return (boolean) method(MANAGER, "load", boolean.class).invokeExact();
        } finally {
            // The mod binds past GlStateManager, whose cache holds again once both binds ran
            GlStateManager.bindTexture(TextureUtil.MISSING_TEXTURE.getGlTextureId());
            GlStateManager.bindTexture(0);
        }
    }

    private static void free() throws Throwable {
        for (int i = 0; i < FONT_TEXTURES.size(); i++) {
            GL11.glDeleteTextures(FONT_TEXTURES.get(i));
        }
        FONT_TEXTURES.clear();
        method(MANAGER, "finish", void.class).invokeExact();
    }

    private static MethodHandle field(String owner, String name, Class<?> type) throws ReflectiveOperationException {
        return MethodHandles.publicLookup().findStaticGetter(mod(owner), name, type);
    }

    private static MethodHandle method(String owner, String name, Class<?> result, Class<?>... parameters)
            throws ReflectiveOperationException {
        return MethodHandles.publicLookup().findStatic(mod(owner), name, MethodType.methodType(result, parameters));
    }

    private static Class<?> mod(String name) throws ClassNotFoundException {
        return Class.forName("alexiil.mc.mod.load." + name, true, CustomLoadingScreenHooks.class.getClassLoader());
    }

    @Override
    public long frameNanos() {
        return frameNanos;
    }

    @Override
    public void frame(int width, int height) throws Throwable {
        // The mod draws from client memory
        if (GL.getCapabilities().OpenGL30) {
            GL30.glBindVertexArray(0);
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL20.glUseProgram(0);
        GL11.glViewport(0, 0, width, height);
        render.invokeExact();
        // Its panorama disables GL_ALPHA, which is no capability, and Minecraft logs an error that is still there
        GL11.glGetError();
    }

    @Override
    public void close() throws Throwable {
        try {
            closeFrame.invokeExact();
            saveTimings.invokeExact((List<?>) timings.invokeExact());
        } finally {
            free();
        }
    }

    /**
     * Draws the first frame on the main thread's own context, where nobody sees it. That loads the textures and fonts
     * while the splash goes on, and a config that fails on its first frame never shows.
     */
    private void handOver() throws Throwable {
        boolean taken = false;
        GlSnapshot game = GlSnapshot.capture();
        try {
            frame(Display.getWidth(), Display.getHeight());
            // The splash's context sees the textures only once they are done
            GL11.glFinish();
            progress((int) (LaunchProgress.state().progress() * MAX_PROGRESS));
            // Counts each mod and stage from here on
            method("ModLoadingListener", "setup", void.class).invokeExact();
            taken = Splash.handOver(this);
        } finally {
            game.restore();
            // A screen that never showed has no timings to save
            if (!taken) {
                closeFrame.invokeExact();
                free();
            }
        }
    }

}
