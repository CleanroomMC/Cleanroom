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
import com.cleanroommc.vectra.VectraCollectors;
import com.cleanroommc.vectra.api.list.objs.ObjList;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.ints.Int2ObjOrderedMap;

import org.jspecify.annotations.Nullable;

import org.lwjgl.sdl.SDLHaptic;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLStdinc;

import java.nio.IntBuffer;
import java.util.Iterator;

/**
 * Force-feedback devices. First use initializes {@code SDL_INIT_HAPTIC}.
 */
public final class Haptics implements Iterable<Haptic> {

    private final Int2ObjOrderedMap<Haptic> devices = Int2ObjMap.linked();

    /**
     * What {@link #list()} hands out, {@code null} once the devices change.
     */
    private ObjList<Haptic> snapshot;

    private boolean started;

    Haptics() { }

    public synchronized int[] ids() {
        ensure();
        IntBuffer ids = SDLHaptic.SDL_GetHaptics();
        if (ids == null) {
            return new int[0];
        }
        try {
            int[] copy = new int[ids.remaining()];
            ids.get(copy);
            return copy;
        } finally {
            SDLStdinc.SDL_free(ids.rewind());
        }
    }

    public synchronized ObjList<Haptic> list() {
        ensure();
        if (snapshot == null) {
            snapshot = devices.valueStream().collect(VectraCollectors.toImmutableObjList());
        }
        return snapshot;
    }

    @Override
    public Iterator<Haptic> iterator() {
        return list().iterator();
    }

    public @Nullable Haptic first() {
        int[] ids = ids();
        return ids.length == 0 ? null : byId(ids[0]);
    }

    public synchronized Haptic byId(int id) {
        ensure();
        Haptic existing = devices.get(id);
        return existing != null ? existing : open(id);
    }

    /**
     * Opens the haptic side of a joystick, if it has one.
     */
    public synchronized @Nullable Haptic open(Joystick joystick) {
        if (joystick == null) {
            throw new IllegalArgumentException("Joystick cannot be null");
        }
        ensure();
        if (!SDLHaptic.SDL_IsJoystickHaptic(joystick.handle())) {
            return null;
        }
        long handle = SDLHaptic.SDL_OpenHapticFromJoystick(joystick.handle());
        if (handle == 0L) {
            return null;
        }
        return track(handle);
    }

    private @Nullable Haptic open(int id) {
        Haptic existing = devices.get(id);
        if (existing != null) {
            return existing;
        }
        long handle = SDLHaptic.SDL_OpenHaptic(id);
        if (handle == 0L) {
            return null;
        }
        return track(handle);
    }

    public synchronized @Nullable Haptic mouse() {
        ensure();
        if (!SDLHaptic.SDL_IsMouseHaptic()) {
            return null;
        }
        long handle = SDLHaptic.SDL_OpenHapticFromMouse();
        if (handle == 0L) {
            return null;
        }
        return track(handle);
    }

    synchronized void ensure() {
        if (started) {
            return;
        }
        SDL.ensureSubsystem(SDLInit.SDL_INIT_HAPTIC);
        started = true;
    }

    synchronized void forget(Haptic haptic) {
        if (devices.removeIf((_, owned) -> owned == haptic)) {
            snapshot = null;
        }
    }

    synchronized void reset() {
        for (Haptic haptic : devices.valueStream().collect(VectraCollectors.toImmutableObjList())) {
            haptic.close();
        }
        devices.clear();
        snapshot = null;
        started = false;
    }

    private Haptic track(long handle) {
        int id = SDLHaptic.SDL_GetHapticID(handle);
        Haptic existing = devices.get(id);
        if (existing != null) {
            SDLHaptic.SDL_CloseHaptic(handle);
            return existing;
        }
        Haptic haptic = new Haptic(id, handle);
        devices.put(id, haptic);
        snapshot = null;
        return haptic;
    }

}
