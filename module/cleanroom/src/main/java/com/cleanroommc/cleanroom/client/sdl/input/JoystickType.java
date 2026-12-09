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

import org.lwjgl.sdl.SDLJoystick;

import java.util.function.Function;
import java.util.stream.Stream;

/**
 * SDL's idea of what a raw joystick is.
 */
public enum JoystickType {

    UNKNOWN(SDLJoystick.SDL_JOYSTICK_TYPE_UNKNOWN),
    GAMEPAD(SDLJoystick.SDL_JOYSTICK_TYPE_GAMEPAD),
    WHEEL(SDLJoystick.SDL_JOYSTICK_TYPE_WHEEL),
    ARCADE_STICK(SDLJoystick.SDL_JOYSTICK_TYPE_ARCADE_STICK),
    FLIGHT_STICK(SDLJoystick.SDL_JOYSTICK_TYPE_FLIGHT_STICK),
    DANCE_PAD(SDLJoystick.SDL_JOYSTICK_TYPE_DANCE_PAD),
    GUITAR(SDLJoystick.SDL_JOYSTICK_TYPE_GUITAR),
    DRUM_KIT(SDLJoystick.SDL_JOYSTICK_TYPE_DRUM_KIT),
    ARCADE_PAD(SDLJoystick.SDL_JOYSTICK_TYPE_ARCADE_PAD),
    THROTTLE(SDLJoystick.SDL_JOYSTICK_TYPE_THROTTLE);

    private static final Int2ObjMap<JoystickType> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(JoystickType::value, Function.identity()));

    private final int value;

    JoystickType(int value) {
        this.value = value;
    }

    public static JoystickType of(int value) {
        return BY_VALUE.getOrDefault(value, UNKNOWN);
    }

    public int value() {
        return value;
    }

}
