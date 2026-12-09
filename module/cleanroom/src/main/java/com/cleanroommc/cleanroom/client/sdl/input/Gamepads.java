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
import com.cleanroommc.cleanroom.client.sdl.events.GamepadEvent;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLGamepad;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_GamepadDeviceEvent;

import java.nio.IntBuffer;

/**
 * Connected, mapped gamepads. First use initializes {@code SDL_INIT_GAMEPAD}.
 */
public final class Gamepads extends Devices<Gamepad> {

    Gamepads() {
        super(SDLInit.SDL_INIT_GAMEPAD);
    }

    @Override
    protected IntBuffer connected() {
        return SDLGamepad.SDL_GetGamepads();
    }

    @Override
    protected Gamepad create(int id) {
        long handle = SDLGamepad.SDL_OpenGamepad(id);
        return handle == 0L ? null : new Gamepad(id, handle);
    }

    @Override
    protected void close(Gamepad pad) {
        SDLGamepad.SDL_CloseGamepad(pad.handle());
    }

    /**
     * Applies a gamepad device event from the window's pump.
     */
    synchronized void handle(SDL_Event event) {
        if (!started) {
            return;
        }
        int type = event.type();
        SDL_GamepadDeviceEvent device = event.gdevice();
        int id = device.which();
        long timestampNs = device.timestamp();
        switch (type) {
            case SDLEvents.SDL_EVENT_GAMEPAD_ADDED -> {
                Gamepad pad = open(id);
                if (pad != null) {
                    SDL.events().post(new GamepadEvent.Added(timestampNs, pad));
                }
            }
            case SDLEvents.SDL_EVENT_GAMEPAD_REMOVED -> {
                remove(id);
                SDL.events().post(new GamepadEvent.Removed(id, timestampNs));
            }
            case SDLEvents.SDL_EVENT_GAMEPAD_REMAPPED -> {
                Gamepad pad = devices.get(id);
                if (pad != null) {
                    SDL.events().post(new GamepadEvent.Remapped(timestampNs, pad));
                }
            }
            case SDLEvents.SDL_EVENT_GAMEPAD_TOUCHPAD_DOWN, SDLEvents.SDL_EVENT_GAMEPAD_TOUCHPAD_UP,
                    SDLEvents.SDL_EVENT_GAMEPAD_TOUCHPAD_MOTION -> {
                org.lwjgl.sdl.SDL_GamepadTouchpadEvent touch = event.gtouchpad();
                Gamepad pad = devices.get(touch.which());
                if (pad == null) {
                    return;
                }
                boolean down = type != SDLEvents.SDL_EVENT_GAMEPAD_TOUCHPAD_UP;
                SDL.events()
                        .post(new GamepadEvent.Touchpad(touch.timestamp(), pad, touch.touchpad(), touch.finger(),
                                touch.x(), touch.y(), touch.pressure(), down));
            }
            case SDLEvents.SDL_EVENT_GAMEPAD_SENSOR_UPDATE -> {
                org.lwjgl.sdl.SDL_GamepadSensorEvent update = event.gsensor();
                Gamepad pad = devices.get(update.which());
                if (pad == null) {
                    return;
                }
                SensorType sensor = SensorType.of(update.sensor());
                float[] data = { update.data(0), update.data(1), update.data(2) };
                SDL.events()
                        .post(new GamepadEvent.Sensor(update.timestamp(), pad, sensor, data,
                                update.sensor_timestamp()));
            }
            default -> { }
        }
    }

}
