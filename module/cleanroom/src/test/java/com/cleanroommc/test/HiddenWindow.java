/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test;

import org.lwjgl.opengl.GL;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.sdl.SDLInit.SDL_INIT_VIDEO;
import static org.lwjgl.sdl.SDLInit.SDL_Init;
import static org.lwjgl.sdl.SDLInit.SDL_Quit;
import static org.lwjgl.sdl.SDLVideo.SDL_CreateWindow;
import static org.lwjgl.sdl.SDLVideo.SDL_DestroyWindow;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CreateContext;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_DestroyContext;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_MakeCurrent;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_HIDDEN;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_OPENGL;

/**
 * A GL context on the calling thread, with a window nobody sees.
 */
public final class HiddenWindow {

    private static long window;
    private static long context;

    private HiddenWindow() { }

    /**
     * Skips the test where no context can be made.
     */
    public static void open(int width, int height) {
        assumeTrue(SDL_Init(SDL_INIT_VIDEO), "no video driver to make a GL context on");
        window = SDL_CreateWindow("", width, height, SDL_WINDOW_OPENGL | SDL_WINDOW_HIDDEN);
        assumeTrue(window != 0, "no GL window");
        context = SDL_GL_CreateContext(window);
        assumeTrue(context != 0 && SDL_GL_MakeCurrent(window, context), "no GL context");
        GL.createCapabilities();
    }

    public static void close() {
        if (context != 0) {
            SDL_GL_DestroyContext(context);
        }
        if (window != 0) {
            SDL_DestroyWindow(window);
        }
        SDL_Quit();
    }

}
