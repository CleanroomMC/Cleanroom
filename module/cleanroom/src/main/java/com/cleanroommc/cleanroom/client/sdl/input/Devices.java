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
import com.cleanroommc.cleanroom.client.sdl.internal.NativeLists;
import com.cleanroommc.vectra.VectraCollectors;
import com.cleanroommc.vectra.api.list.objs.ObjList;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;
import com.cleanroommc.vectra.api.map.ints.Int2ObjOrderedMap;

import org.jspecify.annotations.Nullable;

import java.nio.IntBuffer;
import java.util.Iterator;

/**
 * Connected devices by instance id. First use initializes the SDL subsystem and opens what is connected.
 */
public abstract class Devices<T> implements Iterable<T> {

    protected final Int2ObjOrderedMap<T> devices = Int2ObjMap.linked();
    private final int subsystem;

    /**
     * Events are ignored until this is set.
     */
    protected boolean started;

    /**
     * What {@link #list()} hands out, {@code null} once the devices change.
     */
    private ObjList<T> snapshot;

    protected Devices(int subsystem) {
        this.subsystem = subsystem;
    }

    public synchronized ObjList<T> list() {
        ensure();
        if (snapshot == null) {
            snapshot = devices.valueStream().collect(VectraCollectors.toImmutableObjList());
        }
        return snapshot;
    }

    @Override
    public Iterator<T> iterator() {
        return list().iterator();
    }

    public @Nullable T first() {
        ObjList<T> list = list();
        return list.isEmpty() ? null : list.first();
    }

    public synchronized T byId(int id) {
        ensure();
        return devices.get(id);
    }

    protected synchronized void ensure() {
        if (started) {
            return;
        }
        SDL.ensureSubsystem(subsystem);
        started = true;
        for (int id : NativeLists.ids(connected(), Integer::valueOf)) {
            open(id);
        }
    }

    protected synchronized void reset() {
        devices.forEach((_, device) -> close(device));
        devices.clear();
        snapshot = null;
        started = false;
    }

    /**
     * @return the device, opened if it wasn't, or {@code null} if SDL won't open it
     */
    protected T open(int id) {
        int size = devices.size();
        T device = devices.computeIfAbsent(id, this::create);
        // Pen events open their pen every time, so only a new device drops the snapshot
        if (devices.size() != size) {
            snapshot = null;
        }
        return device;
    }

    /**
     * Closes and forgets a device.
     *
     * @return the device, or {@code null} if it wasn't open
     */
    protected T remove(int id) {
        T device = devices.remove(id);
        if (device != null) {
            snapshot = null;
            close(device);
        }
        return device;
    }

    /**
     * SDL's ids of the connected devices, which the caller frees.
     */
    protected abstract IntBuffer connected();

    protected abstract T create(int id);

    protected abstract void close(T device);

}
