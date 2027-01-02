/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.camera;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.events.CameraEvent;
import com.cleanroommc.cleanroom.client.sdl.input.Devices;

import org.lwjgl.sdl.SDLCamera;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDL_CameraDeviceEvent;
import org.lwjgl.sdl.SDL_Event;

import java.nio.IntBuffer;

/**
 * Connected cameras. First use initializes {@code SDL_INIT_CAMERA}.
 */
public final class Cameras extends Devices<Camera> {

    static final Cameras INSTANCE = new Cameras();

    private Cameras() {
        super(SDLInit.SDL_INIT_CAMERA);
    }

    @Override
    protected IntBuffer connected() {
        return SDLCamera.SDL_GetCameras();
    }

    @Override
    protected Camera create(int id) {
        return new Camera(id);
    }

    @Override
    protected void close(Camera camera) {
        camera.close();
    }

    synchronized void dispatch(SDL_Event event) {
        if (!started) {
            return;
        }
        int type = event.type();
        SDL_CameraDeviceEvent device = event.cdevice();
        int id = device.which();
        long timestampNs = device.timestamp();
        switch (type) {
            case SDLEvents.SDL_EVENT_CAMERA_DEVICE_ADDED ->
                    SDL.events().post(new CameraEvent.Added(timestampNs, open(id)));
            case SDLEvents.SDL_EVENT_CAMERA_DEVICE_REMOVED -> {
                remove(id);
                SDL.events().post(new CameraEvent.Removed(id, timestampNs));
            }
            case SDLEvents.SDL_EVENT_CAMERA_DEVICE_APPROVED -> {
                Camera camera = devices.get(id);
                if (camera != null) {
                    SDL.events().post(new CameraEvent.Approved(timestampNs, camera));
                }
            }
            case SDLEvents.SDL_EVENT_CAMERA_DEVICE_DENIED -> SDL.events().post(new CameraEvent.Denied(id, timestampNs));
            default -> { }
        }
    }

    void clear() {
        reset();
    }

}
