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

import com.cleanroommc.cleanroom.client.sdl.internal.NativeLists;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.list.objs.ObjList;

import com.google.common.base.Strings;

import org.lwjgl.sdl.SDLTouch;
import org.lwjgl.sdl.SDL_Finger;

/**
 * One touch device.
 */
public final class Touch implements Named {

    private final long id;

    Touch(long id) {
        this.id = id;
    }

    public long id() {
        return id;
    }

    @Override
    public String name() {
        return Strings.nullToEmpty(SDLTouch.SDL_GetTouchDeviceName(id));
    }

    public TouchKind kind() {
        return TouchKind.of(SDLTouch.SDL_GetTouchDeviceType(id));
    }

    public ObjList<Finger> fingers() {
        return NativeLists.pointers(SDLTouch.SDL_GetTouchFingers(id), SDL_Finger::createSafe, finger -> new Finger(
                        finger.id(), finger.x(), finger.y(), finger.pressure()));
    }

}
