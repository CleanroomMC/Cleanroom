/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl;

import com.cleanroommc.cleanroom.boot.splash.GlSnapshot;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.crash.CrashReportHooks;

import net.minecraft.crash.CrashReport;
import net.minecraftforge.fml.common.FMLCommonHandler;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLCapabilities;

import java.io.File;
import java.util.List;

/**
 * Moves the window's context between the main thread and the splash while Minecraft loads. The splash draws with the
 * window's context on its own thread, and the main thread loads on a context that shares its objects. The main
 * thread's GL state moves with it, so {@code GlStateManager}'s cache holds on either context. Every step runs on the
 * main thread.
 */
public final class SplashContext {

    private static SharedGLContext shared;
    private static GLCapabilities capabilities;
    private static boolean loading;
    private static int maxTextureSize;

    private SplashContext() { }

    /**
     * At {@code beginMinecraftLoading}.
     */
    public static void start() {
        loading = true;
        Window window = SDL.window();
        if (window == null || !Splash.inWindow()) {
            return;
        }
        capabilities = GL.getCapabilities();
        shared = SharedGLContext.create(window);
        GlSnapshot state = GlSnapshot.capture();
        window.releaseContext();
        shared.makeCurrent();
        state.transfer();
        Splash.resume();
    }

    /**
     * Takes the window's context back, for work that makes objects its shared context can't share, such as framebuffers
     * and vertex arrays.
     */
    public static void pause() {
        if (shared == null) {
            return;
        }
        Splash.pause();
        GlSnapshot state = GlSnapshot.capture();
        shared.release();
        SDL.window().makeCurrent();
        GL.setCapabilities(capabilities);
        state.transfer();
    }

    public static void resume() {
        if (shared == null) {
            return;
        }
        GlSnapshot state = GlSnapshot.capture();
        SDL.window().releaseContext();
        shared.makeCurrent();
        state.transfer();
        Splash.resume();
    }

    /**
     * Once Minecraft has loaded, or failed to.
     */
    public static void finish() {
        if (shared != null) {
            pause();
            shared.close();
            shared = null;
            capabilities = null;
        }
        SDL.closeSplash();
        loading = false;
    }

    /**
     * Whether Minecraft is between {@link #start} and {@link #finish}.
     */
    public static boolean loading() {
        return loading;
    }

    /**
     * The first call asks GL, so it needs a thread with a context.
     */
    public static int maxTextureSize() {
        if (maxTextureSize == 0) {
            maxTextureSize = GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
        }
        return maxTextureSize;
    }

    /**
     * Shows a crash in the splash while Minecraft loads, or the problems a digester reframes it as, and the game exits
     * once the player quits. Once the splash has closed it does nothing, and the caller handles the crash.
     */
    public static void crash(CrashReport report) {
        File file = report.getFile();
        List<String> problems = CrashReportHooks.problems(report);
        boolean shown = problems.isEmpty()
                ? Splash.crash(report.getDescription(), report.getCompleteReport(), file == null ? null : file.toPath())
                : Splash.report(problems);
        if (shown) {
            FMLCommonHandler.instance().handleExit(file == null ? -2 : -1);
        }
    }

    /**
     * The game quits only once it has loaded, so the window goes away as soon as the player closes it.
     */
    public static void hideIfClosed() {
        Window window = SDL.window();
        if (window != null && Splash.closeRequested() && !window.hidden()) {
            window.hide();
        }
    }

}
