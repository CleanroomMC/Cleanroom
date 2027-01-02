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

import com.cleanroommc.vectra.VectraCollectors;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;

import org.lwjgl.sdl.SDLFileSystem;

import java.util.function.Function;
import java.util.stream.Stream;

/**
 * OS well-known folders from {@code SDL_GetUserFolder}.
 */
public enum Folder {

    HOME(SDLFileSystem.SDL_FOLDER_HOME),
    DESKTOP(SDLFileSystem.SDL_FOLDER_DESKTOP),
    DOCUMENTS(SDLFileSystem.SDL_FOLDER_DOCUMENTS),
    DOWNLOADS(SDLFileSystem.SDL_FOLDER_DOWNLOADS),
    MUSIC(SDLFileSystem.SDL_FOLDER_MUSIC),
    PICTURES(SDLFileSystem.SDL_FOLDER_PICTURES),
    PUBLIC_SHARE(SDLFileSystem.SDL_FOLDER_PUBLICSHARE),
    SAVED_GAMES(SDLFileSystem.SDL_FOLDER_SAVEDGAMES),
    SCREENSHOTS(SDLFileSystem.SDL_FOLDER_SCREENSHOTS),
    TEMPLATES(SDLFileSystem.SDL_FOLDER_TEMPLATES),
    VIDEOS(SDLFileSystem.SDL_FOLDER_VIDEOS);

    private static final Int2ObjMap<Folder> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(Folder::value, Function.identity()));

    private final int value;

    Folder(int value) {
        this.value = value;
    }

    public static Folder of(int value) {
        return BY_VALUE.get(value);
    }

    public int value() {
        return value;
    }

}
