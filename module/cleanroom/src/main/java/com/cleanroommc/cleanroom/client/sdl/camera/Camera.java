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

import com.cleanroommc.cleanroom.client.sdl.SDLException;
import com.cleanroommc.cleanroom.client.sdl.internal.NativeLists;
import com.cleanroommc.cleanroom.client.sdl.internal.Surfaces;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.list.objs.ObjList;

import com.google.common.base.Strings;

import org.lwjgl.sdl.SDLCamera;
import org.lwjgl.sdl.SDL_CameraSpec;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.system.MemoryStack;

import java.awt.image.BufferedImage;
import java.nio.LongBuffer;

/**
 * One camera. {@link #open} acquires the device, {@link #acquire} copies the latest frame into a Java image.
 */
public final class Camera implements AutoCloseable, Named {

    private final int id;

    private long handle;

    Camera(int id) {
        this.id = id;
    }

    private static CameraSpec fromNative(SDL_CameraSpec spec) {
        return new CameraSpec(spec.width(), spec.height(), spec.format(), spec.framerate_numerator(),
                spec.framerate_denominator());
    }

    public int id() {
        return id;
    }

    @Override
    public String name() {
        return Strings.nullToEmpty(SDLCamera.SDL_GetCameraName(id));
    }

    public CameraPosition position() {
        return CameraPosition.of(SDLCamera.SDL_GetCameraPosition(id));
    }

    public ObjList<CameraSpec> formats() {
        return NativeLists.pointers(SDLCamera.SDL_GetCameraSupportedFormats(id), SDL_CameraSpec::createSafe,
                Camera::fromNative);
    }

    public boolean opened() {
        return handle != 0L;
    }

    public Camera open() {
        return open(null);
    }

    public Camera open(CameraSpec spec) {
        if (handle != 0L) {
            return this;
        }
        if (spec == null) {
            handle = SDLCamera.SDL_OpenCamera(id, null);
        } else {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                SDL_CameraSpec nativeSpec = SDL_CameraSpec.calloc(stack)
                        .format(spec.format())
                        .width(spec.width())
                        .height(spec.height())
                        .framerate_numerator(spec.fpsNumerator())
                        .framerate_denominator(spec.fpsDenominator());
                handle = SDLCamera.SDL_OpenCamera(id, nativeSpec);
            }
        }
        if (handle == 0L) {
            throw new SDLException("SDL_OpenCamera failed: " + org.lwjgl.sdl.SDLError.SDL_GetError());
        }
        return this;
    }

    public CameraPermission permission() {
        if (handle == 0L) {
            return CameraPermission.PENDING;
        }
        return CameraPermission.of(SDLCamera.SDL_GetCameraPermissionState(handle));
    }

    public CameraSpec spec() {
        if (handle == 0L) {
            return null;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_CameraSpec nativeSpec = SDL_CameraSpec.calloc(stack);
            if (!SDLCamera.SDL_GetCameraFormat(handle, nativeSpec)) {
                return null;
            }
            return fromNative(nativeSpec);
        }
    }

    /**
     * @return the latest frame, or {@code null} if none is ready
     */
    public Frame acquire() {
        if (handle == 0L) {
            throw new IllegalStateException("The camera is not open");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer timestamp = stack.mallocLong(1);
            SDL_Surface surface = SDLCamera.SDL_AcquireCameraFrame(handle, timestamp);
            if (surface == null) {
                return null;
            }
            try {
                return new Frame(surface.w(), surface.h(), surface.format(), timestamp.get(0),
                        Surfaces.toImage(surface));
            } finally {
                SDLCamera.SDL_ReleaseCameraFrame(handle, surface);
            }
        }
    }

    @Override
    public void close() {
        if (handle == 0L) {
            return;
        }
        SDLCamera.SDL_CloseCamera(handle);
        handle = 0L;
    }

    long handle() {
        return handle;
    }

    /**
     * @param timestampNs SDL's timestamp, or {@code 0} if unknown
     */
    public record Frame(int width, int height, int format, long timestampNs, BufferedImage image) { }

}
