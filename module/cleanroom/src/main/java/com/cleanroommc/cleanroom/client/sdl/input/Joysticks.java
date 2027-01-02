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

import com.cleanroommc.cleanroom.client.sdl.Power;
import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.events.JoystickEvent;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLJoystick;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_JoyBatteryEvent;
import org.lwjgl.sdl.SDL_JoyDeviceEvent;

import java.nio.IntBuffer;

/**
 * Connected raw joysticks. First use initializes {@code SDL_INIT_JOYSTICK}.
 */
public final class Joysticks extends Devices<Joystick> {

    Joysticks() {
        super(SDLInit.SDL_INIT_JOYSTICK);
    }

    @Override
    protected IntBuffer connected() {
        return SDLJoystick.SDL_GetJoysticks();
    }

    @Override
    protected Joystick create(int id) {
        long handle = SDLJoystick.SDL_OpenJoystick(id);
        return handle == 0L ? null : new Joystick(id, handle);
    }

    @Override
    protected void close(Joystick stick) {
        SDLJoystick.SDL_CloseJoystick(stick.handle());
    }

    synchronized void handle(SDL_Event event) {
        if (!started) {
            return;
        }
        int type = event.type();
        switch (type) {
            case SDLEvents.SDL_EVENT_JOYSTICK_ADDED -> {
                SDL_JoyDeviceEvent device = event.jdevice();
                Joystick stick = open(device.which());
                if (stick != null) {
                    SDL.events().post(new JoystickEvent.Added(device.timestamp(), stick));
                }
            }
            case SDLEvents.SDL_EVENT_JOYSTICK_REMOVED -> {
                SDL_JoyDeviceEvent device = event.jdevice();
                int id = device.which();
                remove(id);
                SDL.events().post(new JoystickEvent.Removed(id, device.timestamp()));
            }
            case SDLEvents.SDL_EVENT_JOYSTICK_BATTERY_UPDATED -> {
                SDL_JoyBatteryEvent battery = event.jbattery();
                Joystick stick = devices.get(battery.which());
                if (stick != null) {
                    Power.State state = Power.State.of(battery.state());
                    int percent = battery.percent();
                    SDL.events().post(new JoystickEvent.Battery(battery.timestamp(), stick, state, percent));
                }
            }
            default -> { }
        }
    }

}
