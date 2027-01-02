/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.video;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.internal.NativeLists;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.list.objs.ObjList;

import com.google.common.base.Strings;
import org.jspecify.annotations.Nullable;

import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.system.MemoryStack;

/**
 * One connected display.
 */
public final class Display implements Named {

    private final int id;

    Display(int id) {
        this.id = id;
    }

    static DisplayMode snapshot(SDL_DisplayMode mode) {
        return new DisplayMode(mode.displayID(), mode.format(), mode.w(), mode.h(), mode.pixel_density(),
                mode.refresh_rate());
    }

    public int id() {
        return id;
    }

    @Override
    public String name() {
        return Strings.nullToEmpty(SDLVideo.SDL_GetDisplayName(id));
    }

    public Bounds bounds() {
        return bounds(false);
    }

    private Bounds bounds(boolean usable) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_Rect rect = SDL_Rect.calloc(stack);
            if (usable) {
                SDL.check(SDLVideo.SDL_GetDisplayUsableBounds(id, rect), "SDL_GetDisplayUsableBounds");
            } else {
                SDL.check(SDLVideo.SDL_GetDisplayBounds(id, rect), "SDL_GetDisplayBounds");
            }
            return new Bounds(rect.x(), rect.y(), rect.w(), rect.h());
        }
    }

    public Bounds usableBounds() {
        return bounds(true);
    }

    public float contentScale() {
        return SDLVideo.SDL_GetDisplayContentScale(id);
    }

    public @Nullable DisplayMode desktopMode() {
        SDL_DisplayMode mode = SDLVideo.SDL_GetDesktopDisplayMode(id);
        return mode == null ? null : snapshot(mode);
    }

    public @Nullable DisplayMode currentMode() {
        SDL_DisplayMode mode = SDLVideo.SDL_GetCurrentDisplayMode(id);
        return mode == null ? null : snapshot(mode);
    }

    public ObjList<DisplayMode> modes() {
        return NativeLists.pointers(SDLVideo.SDL_GetFullscreenDisplayModes(id), SDL_DisplayMode::createSafe,
                Display::snapshot);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Display display && display.id == id;
    }

    @Override
    public int hashCode() {
        return id;
    }

    DisplayMode match(int width, int height, float refreshRate) {
        DisplayMode best = null;
        for (DisplayMode mode : modes()) {
            if (!mode.matches(width, height, 0)) {
                continue;
            }
            if (refreshRate <= 0 || mode.matches(width, height, refreshRate)) {
                return mode;
            }
            if (best == null) {
                best = mode;
            }
        }
        return best;
    }

    public record Bounds(int x, int y, int width, int height) { }

}
