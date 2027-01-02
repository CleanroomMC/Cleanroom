/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.hid;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.SDLException;
import com.cleanroommc.vectra.api.list.objs.ObjList;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.common.base.Strings;

import org.lwjgl.sdl.SDLHIDAPI;
import org.lwjgl.sdl.SDL_hid_device_info;

/**
 * Raw HID enumeration. First use calls {@code SDL_hid_init}.
 */
public final class Hid {

    static final Hid INSTANCE = new Hid();

    private static final ObjSet<HidDevice> OPEN = ObjSet.create();

    private static boolean started;

    private Hid() { }

    static synchronized void closeAll() {
        for (HidDevice device : ObjList.copyOf(OPEN)) {
            device.close();
        }
        OPEN.clear();
        if (started) {
            SDLHIDAPI.SDL_hid_exit();
            started = false;
        }
    }

    static synchronized void forget(HidDevice device) {
        OPEN.remove(device);
    }

    static HidInfo fromNative(SDL_hid_device_info info) {
        return new HidInfo(Strings.nullToEmpty(info.pathString()), Short.toUnsignedInt(info.vendor_id()),
                Short.toUnsignedInt(info.product_id()), Strings.nullToEmpty(info.serial_numberString()),
                Strings.nullToEmpty(info.manufacturer_stringString()), Strings.nullToEmpty(info.product_stringString()),
                Short.toUnsignedInt(info.usage_page()), Short.toUnsignedInt(info.usage()), HidBus.of(info.bus_type()));
    }

    private static synchronized void ensure() {
        if (started) {
            return;
        }
        if (SDLHIDAPI.SDL_hid_init() < 0) {
            throw new SDLException("SDL_hid_init failed");
        }
        started = true;
    }

    private static synchronized HidDevice track(long handle, String call) {
        SDL.checkHandle(handle, call);
        HidDevice device = new HidDevice(handle);
        OPEN.add(device);
        return device;
    }

    public ObjList<HidInfo> enumerate() {
        return enumerate(0, 0);
    }

    public ObjList<HidInfo> enumerate(int vendor, int product) {
        ensure();
        SDL_hid_device_info head = SDLHIDAPI.SDL_hid_enumerate((short) vendor, (short) product);
        if (head == null) {
            return ObjList.of();
        }
        try {
            ObjList.Builder<HidInfo> devices = ObjList.builder();
            for (SDL_hid_device_info info = head; info != null; info = info.next()) {
                devices.add(fromNative(info));
            }
            return devices.build();
        } finally {
            SDLHIDAPI.SDL_hid_free_enumeration(head);
        }
    }

    public HidDevice open(int vendor, int product) {
        return open(vendor, product, null);
    }

    public HidDevice open(int vendor, int product, String serial) {
        ensure();
        long handle = SDLHIDAPI.SDL_hid_open((short) vendor, (short) product, serial);
        return track(handle, "SDL_hid_open");
    }

    public HidDevice openPath(String path) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("Path cannot be empty");
        }
        ensure();
        long handle = SDLHIDAPI.SDL_hid_open_path(path);
        return track(handle, "SDL_hid_open_path");
    }

    public int changeCount() {
        ensure();
        return SDLHIDAPI.SDL_hid_device_change_count();
    }

}
