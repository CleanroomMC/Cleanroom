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
import com.cleanroommc.vectra.api.list.objs.ObjList;

import com.google.common.base.Strings;
import org.jspecify.annotations.Nullable;

import org.lwjgl.sdl.SDLVideo;

import java.util.Iterator;

/**
 * Connected displays. Requires the video subsystem.
 */
public final class Displays implements Iterable<Display> {

    static final Displays INSTANCE = new Displays();

    private Displays() { }

    public ObjList<Display> all() {
        SDL.ensureVideo();
        return NativeLists.ids(SDLVideo.SDL_GetDisplays(), Display::new);
    }

    @Override
    public Iterator<Display> iterator() {
        return all().iterator();
    }

    public @Nullable Display primary() {
        SDL.ensureVideo();
        int id = SDLVideo.SDL_GetPrimaryDisplay();
        return id == 0 ? null : new Display(id);
    }

    public @Nullable Display of(int id) {
        return id == 0 ? null : new Display(id);
    }

    public String driver() {
        SDL.ensureVideo();
        return Strings.nullToEmpty(SDLVideo.SDL_GetCurrentVideoDriver());
    }

}
