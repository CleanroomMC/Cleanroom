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

import com.cleanroommc.vectra.VectraCollectors;
import com.cleanroommc.vectra.api.map.ints.Int2ObjMap;

import org.lwjgl.sdl.SDLSensor;

import java.util.function.Function;
import java.util.stream.Stream;

/**
 * SDL sensor kinds, including left/right Joy-Con variants.
 */
public enum SensorType {

    INVALID(SDLSensor.SDL_SENSOR_INVALID),
    UNKNOWN(SDLSensor.SDL_SENSOR_UNKNOWN),
    ACCEL(SDLSensor.SDL_SENSOR_ACCEL),
    GYRO(SDLSensor.SDL_SENSOR_GYRO),
    ACCEL_L(SDLSensor.SDL_SENSOR_ACCEL_L),
    GYRO_L(SDLSensor.SDL_SENSOR_GYRO_L),
    ACCEL_R(SDLSensor.SDL_SENSOR_ACCEL_R),
    GYRO_R(SDLSensor.SDL_SENSOR_GYRO_R);

    private static final Int2ObjMap<SensorType> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(SensorType::value, Function.identity()));

    private final int value;

    SensorType(int value) {
        this.value = value;
    }

    public static SensorType of(int value) {
        return BY_VALUE.getOrDefault(value, UNKNOWN);
    }

    public int value() {
        return value;
    }

}
