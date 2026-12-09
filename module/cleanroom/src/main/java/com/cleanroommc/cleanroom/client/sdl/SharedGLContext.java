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

import com.cleanroommc.lwjgly.spi.WindowBridge;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLVideo;

/**
 * A hidden SDL surface and GL context sharing objects with the main window.
 */
public final class SharedGLContext implements WindowBridge.SharedContext {

    private final Window window;
    private final long surface;
    private final long context;

    private GLCapabilities capabilities;
    private boolean closed;

    private SharedGLContext(Window window, long surface, long context) {
        this.window = window;
        this.surface = surface;
        this.context = context;
    }

    /**
     * Creates a context sharing objects with {@code window}'s GL context.
     * The calling thread keeps whichever context was current on it.
     */
    public static SharedGLContext create(Window window) {
        if (window == null) {
            throw new IllegalStateException("The SDL window does not exist");
        }
        long previousWindow = SDLVideo.SDL_GL_GetCurrentWindow();
        long previousContext = SDLVideo.SDL_GL_GetCurrentContext();
        long surface = SDL.checkHandle(SDLVideo.SDL_CreateWindow("Cleanroom Shared Context", 1, 1,
                        SDLVideo.SDL_WINDOW_OPENGL | SDLVideo.SDL_WINDOW_HIDDEN),
                "SDL_CreateWindow");
        long context = 0L;
        try {
            if (previousContext == 0L) {
                window.makeCurrent();
            }
            SDL.check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 1),
                    "SDL_GL_SetAttribute(SDL_GL_SHARE_WITH_CURRENT_CONTEXT)");
            context = SDL.checkHandle(SDLVideo.SDL_GL_CreateContext(surface), "SDL_GL_CreateContext");
            SDL.check(SDLVideo.SDL_GL_MakeCurrent(previousWindow, previousContext), "SDL_GL_MakeCurrent");
            return new SharedGLContext(window, surface, context);
        } catch (RuntimeException failure) {
            SDLVideo.SDL_GL_MakeCurrent(previousWindow, previousContext);
            if (context != 0L) {
                SDLVideo.SDL_GL_DestroyContext(context);
            }
            SDLVideo.SDL_DestroyWindow(surface);
            throw failure;
        } finally {
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 0);
        }
    }

    @Override
    public boolean isCurrent() {
        return !this.closed && SDLVideo.SDL_GL_GetCurrentContext() == this.context;
    }

    @Override
    public void makeCurrent() {
        this.ensureOpen();
        SDL.check(SDLVideo.SDL_GL_MakeCurrent(surface, context), "SDL_GL_MakeCurrent");
        if (this.capabilities == null) {
            this.capabilities = GL.createCapabilities();
        } else {
            GL.setCapabilities(this.capabilities);
        }
    }

    @Override
    public void release() {
        if (this.closed || SDLVideo.SDL_GL_GetCurrentContext() != this.context) {
            return;
        }
        SDL.check(SDLVideo.SDL_GL_MakeCurrent(surface, 0L), "SDL_GL_MakeCurrent");
        GL.setCapabilities(null);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        if (SDLVideo.SDL_GL_GetCurrentContext() == this.context) {
            SDLVideo.SDL_GL_MakeCurrent(this.surface, 0L);
            GL.setCapabilities(null);
        }
        long window = SDLVideo.SDL_GL_GetCurrentWindow();
        long current = SDLVideo.SDL_GL_GetCurrentContext();
        SDLVideo.SDL_GL_DestroyContext(this.context);
        SDLVideo.SDL_DestroyWindow(this.surface);
        // SDL_DestroyWindow unbinds the calling thread's context when the surface is the window any thread last made current
        if (current != 0L && SDLVideo.SDL_GL_GetCurrentContext() != current) {
            SDL.check(SDLVideo.SDL_GL_MakeCurrent(window, current), "SDL_GL_MakeCurrent");
        }
        this.capabilities = null;
    }

    private void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("The shared GL context is closed");
        }
    }

}
