/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.input;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.Window;

import org.lwjgl.sdl.SDLMouse;

/**
 * Pointer position, buttons, grab and cursor for the host window.
 *
 * <p>Coordinates are SDL's, origin at the top-left. LWJGLY still flips Y for {@code org.lwjgl.input.Mouse}.
 */
public final class Mouse {

    Mouse() { }

    private static Window required() {
        Window window = SDL.window();
        if (window == null) {
            throw new IllegalStateException("There is no SDL window to point at yet");
        }
        return window;
    }

    public float x() {
        Window window = SDL.window();
        return window == null ? 0.0F : window.mouseX();
    }

    public float y() {
        Window window = SDL.window();
        return window == null ? 0.0F : window.mouseY();
    }

    public boolean button(MouseButton button) {
        Window window = SDL.window();
        return button != null && window != null && window.mouseButtonDown(button.value());
    }

    public boolean grabbed() {
        Window window = SDL.window();
        return window != null && window.mouseGrabbed();
    }

    public Mouse grabbed(boolean grab) {
        required().grabMouse(grab);
        return this;
    }

    public Mouse position(float x, float y) {
        required().mousePosition(x, y);
        return this;
    }

    public boolean visible() {
        return SDLMouse.SDL_CursorVisible();
    }

    public Mouse visible(boolean visible) {
        if (visible) {
            SDL.check(SDLMouse.SDL_ShowCursor(), "SDL_ShowCursor");
        } else {
            SDL.check(SDLMouse.SDL_HideCursor(), "SDL_HideCursor");
        }
        return this;
    }

    public Mouse cursor(SystemCursor cursor) {
        if (cursor == null) {
            throw new IllegalArgumentException("Cursor cannot be null");
        }
        Cursor.system(cursor).apply();
        return this;
    }

    public Mouse cursor(Cursor cursor) {
        if (cursor == null) {
            SDL.check(SDLMouse.SDL_SetCursor(SDLMouse.SDL_GetDefaultCursor()), "SDL_SetCursor");
            return this;
        }
        cursor.apply();
        return this;
    }

}
