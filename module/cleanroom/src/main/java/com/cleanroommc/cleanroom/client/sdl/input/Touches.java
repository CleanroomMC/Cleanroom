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
import com.cleanroommc.cleanroom.client.sdl.events.TouchEvent;
import com.cleanroommc.vectra.api.list.objs.ObjList;

import org.jspecify.annotations.Nullable;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLStdinc;
import org.lwjgl.sdl.SDLTouch;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_PinchFingerEvent;
import org.lwjgl.sdl.SDL_TouchFingerEvent;

import java.nio.LongBuffer;
import java.util.Iterator;

/**
 * Touchscreens and trackpads. No extra SDL subsystem as video already delivers the events.
 */
public final class Touches implements Iterable<Touch> {

    Touches() { }

    public ObjList<Touch> list() {
        LongBuffer ids = SDLTouch.SDL_GetTouchDevices();
        if (ids == null) {
            return ObjList.of();
        }
        try {
            ObjList.Builder<Touch> devices = ObjList.builder(ids.remaining());
            while (ids.hasRemaining()) {
                devices.add(new Touch(ids.get()));
            }
            return devices.build();
        } finally {
            SDLStdinc.SDL_free(ids.rewind());
        }
    }

    @Override
    public Iterator<Touch> iterator() {
        return list().iterator();
    }

    public @Nullable Touch first() {
        ObjList<Touch> touches = list();
        return touches.isEmpty() ? null : touches.first();
    }

    public @Nullable Touch byId(long id) {
        for (Touch touch : list()) {
            if (touch.id() == id) {
                return touch;
            }
        }
        return null;
    }

    void handle(SDL_Event event) {
        int type = event.type();
        switch (type) {
            case SDLEvents.SDL_EVENT_FINGER_DOWN -> {
                SDL_TouchFingerEvent finger = event.tfinger();
                SDL.events()
                        .post(new TouchEvent.Down(finger.windowID(), finger.timestamp(), finger.touchID(),
                                finger.fingerID(), finger.x(), finger.y(), finger.pressure()));
            }
            case SDLEvents.SDL_EVENT_FINGER_UP -> {
                SDL_TouchFingerEvent finger = event.tfinger();
                SDL.events()
                        .post(new TouchEvent.Up(finger.windowID(), finger.timestamp(), finger.touchID(),
                                finger.fingerID(), finger.x(), finger.y(), finger.pressure()));
            }
            case SDLEvents.SDL_EVENT_FINGER_MOTION -> {
                SDL_TouchFingerEvent finger = event.tfinger();
                SDL.events()
                        .post(new TouchEvent.Motion(finger.windowID(), finger.timestamp(), finger.touchID(),
                                finger.fingerID(), finger.x(), finger.y(), finger.dx(), finger.dy(),
                                finger.pressure()));
            }
            case SDLEvents.SDL_EVENT_FINGER_CANCELED -> {
                SDL_TouchFingerEvent finger = event.tfinger();
                SDL.events()
                        .post(new TouchEvent.Canceled(finger.windowID(), finger.timestamp(), finger.touchID(),
                                finger.fingerID(), finger.x(), finger.y(), finger.pressure()));
            }
            case SDLEvents.SDL_EVENT_PINCH_BEGIN -> {
                SDL_PinchFingerEvent pinch = event.pinch();
                SDL.events().post(new TouchEvent.PinchBegin(pinch.windowID(), pinch.timestamp(), pinch.scale()));
            }
            case SDLEvents.SDL_EVENT_PINCH_UPDATE -> {
                SDL_PinchFingerEvent pinch = event.pinch();
                SDL.events().post(new TouchEvent.PinchUpdate(pinch.windowID(), pinch.timestamp(), pinch.scale()));
            }
            case SDLEvents.SDL_EVENT_PINCH_END -> {
                SDL_PinchFingerEvent pinch = event.pinch();
                SDL.events().post(new TouchEvent.PinchEnd(pinch.windowID(), pinch.timestamp(), pinch.scale()));
            }
            default -> { }
        }
    }

}
