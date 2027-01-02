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
import com.cleanroommc.cleanroom.client.sdl.internal.Surfaces;
import com.cleanroommc.vectra.VectraCollectors;
import com.cleanroommc.vectra.api.list.objs.ObjList;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.enums.Enum2ObjMap;

import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDL_Surface;

import java.awt.image.BufferedImage;

/**
 * A color cursor owned by the caller. Destroy it, or let {@link SDL#shutdown()} do so.
 */
public final class Cursor implements AutoCloseable {

    private static final Enum2ObjMap<SystemCursor, Cursor> SYSTEM = new Enum2ObjMap<>(SystemCursor.class);
    private static final ObjSet<Cursor> CUSTOM = ObjSet.create();

    private final long handle;
    private final boolean system;

    private boolean closed;

    private Cursor(long handle, boolean system) {
        this.handle = handle;
        this.system = system;
    }

    public static Cursor of(BufferedImage image) {
        return of(image, 0, 0);
    }

    public static Cursor of(BufferedImage image, int hotX, int hotY) {
        SDL_Surface surface = Surfaces.from(image);
        try {
            long handle = SDL.checkHandle(SDLMouse.SDL_CreateColorCursor(surface, hotX, hotY), "SDL_CreateColorCursor");
            Cursor cursor = new Cursor(handle, false);
            track(cursor);
            return cursor;
        } finally {
            SDLSurface.SDL_DestroySurface(surface);
        }
    }

    static synchronized Cursor system(SystemCursor kind) {
        return SYSTEM.computeIfAbsent(kind, owned -> new Cursor(SDL.checkHandle(
                                SDLMouse.SDL_CreateSystemCursor(owned.value()), "SDL_CreateSystemCursor"),
                        true));
    }

    static synchronized void closeAll() {
        for (Cursor cursor : SYSTEM.valueStream().collect(VectraCollectors.toImmutableObjList())) {
            cursor.close();
        }
        SYSTEM.clear();
        for (Cursor cursor : ObjList.copyOf(CUSTOM)) {
            cursor.close();
        }
        CUSTOM.clear();
    }

    private static synchronized void track(Cursor cursor) {
        CUSTOM.add(cursor);
    }

    private static synchronized void forget(Cursor cursor) {
        CUSTOM.remove(cursor);
        if (cursor.system) {
            SYSTEM.removeIf((_, owned) -> owned == cursor);
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        SDLMouse.SDL_DestroyCursor(handle);
        forget(this);
    }

    void apply() {
        ensureOpen();
        SDL.check(SDLMouse.SDL_SetCursor(handle), "SDL_SetCursor");
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("The cursor is closed");
        }
    }

}
