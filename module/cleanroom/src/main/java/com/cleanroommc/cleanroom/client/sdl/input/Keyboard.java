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

import com.google.common.base.Strings;

import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.system.MemoryStack;

import java.nio.ShortBuffer;

/**
 * Physical and layout-aware key state for the host window.
 */
public final class Keyboard {

    Keyboard() { }

    /**
     * @return whether {@code scancode} is held on the host window
     */
    public boolean down(Scancode scancode) {
        if (scancode == null) {
            return false;
        }
        Window window = SDL.window();
        return window != null && window.keyDown(scancode.value());
    }

    /**
     * @return whether the key that currently produces {@code keycode} is held
     */
    public boolean down(Keycode keycode) {
        if (keycode == null) {
            return false;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ShortBuffer unused = stack.mallocShort(1);
            int scancode = SDLKeyboard.SDL_GetScancodeFromKey(keycode.value(), unused);
            Window window = SDL.window();
            return window != null && window.keyDown(scancode);
        }
    }

    /**
     * @return the current modifier bits
     */
    public KeyModifier mods() {
        if (SDL.window() == null) {
            return KeyModifier.none();
        }
        return KeyModifier.of(SDLKeyboard.SDL_GetModState() & 0xFFFF);
    }

    /**
     * @return SDL's name for {@code scancode}, such as {@code "W"}
     */
    public String name(Scancode scancode) {
        if (scancode == null) {
            return "";
        }
        return Strings.nullToEmpty(SDLKeyboard.SDL_GetScancodeName(scancode.value()));
    }

    /**
     * @return SDL's name for {@code keycode}
     */
    public String name(Keycode keycode) {
        if (keycode == null) {
            return "";
        }
        return Strings.nullToEmpty(SDLKeyboard.SDL_GetKeyName(keycode.value()));
    }

    /**
     * Asks SDL to release every key. The host window also synthesizes key-ups on focus loss.
     */
    public void reset() {
        SDLKeyboard.SDL_ResetKeyboard();
    }

}
