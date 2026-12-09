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
import com.cleanroommc.cleanroom.client.sdl.events.SensorEvent;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLSensor;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_SensorEvent;

import java.nio.IntBuffer;

/**
 * Standalone sensors. First use initializes {@code SDL_INIT_SENSOR}.
 */
public final class Sensors extends Devices<Sensor> {

    Sensors() {
        super(SDLInit.SDL_INIT_SENSOR);
    }

    @Override
    protected IntBuffer connected() {
        return SDLSensor.SDL_GetSensors();
    }

    @Override
    protected Sensor create(int id) {
        long handle = SDLSensor.SDL_OpenSensor(id);
        return handle == 0L ? null : new Sensor(id, handle);
    }

    @Override
    protected void close(Sensor sensor) {
        SDLSensor.SDL_CloseSensor(sensor.handle());
    }

    synchronized void handle(SDL_Event event) {
        if (!started) {
            return;
        }
        int type = event.type();
        if (type == SDLEvents.SDL_EVENT_SENSOR_UPDATE) {
            SDL_SensorEvent update = event.sensor();
            Sensor sensor = devices.get(update.which());
            if (sensor == null) {
                return;
            }
            float[] data = { update.data(0), update.data(1), update.data(2) };
            SDL.events().post(new SensorEvent.Updated(update.timestamp(), sensor, data, update.sensor_timestamp()));
        }
        // Standalone sensors have no add/remove event
    }

}
