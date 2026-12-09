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

import org.lwjgl.sdl.SDLGamepad;

import java.util.function.Function;
import java.util.stream.Stream;

/**
 * SDL gamepad axes.
 */
public enum GamepadAxis {

    LEFT_X(SDLGamepad.SDL_GAMEPAD_AXIS_LEFTX),
    LEFT_Y(SDLGamepad.SDL_GAMEPAD_AXIS_LEFTY),
    RIGHT_X(SDLGamepad.SDL_GAMEPAD_AXIS_RIGHTX),
    RIGHT_Y(SDLGamepad.SDL_GAMEPAD_AXIS_RIGHTY),
    LEFT_TRIGGER(SDLGamepad.SDL_GAMEPAD_AXIS_LEFT_TRIGGER),
    RIGHT_TRIGGER(SDLGamepad.SDL_GAMEPAD_AXIS_RIGHT_TRIGGER);

    private static final Int2ObjMap<GamepadAxis> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(GamepadAxis::value, Function.identity()));

    private final int value;

    GamepadAxis(int value) {
        this.value = value;
    }

    public static GamepadAxis of(int value) {
        return BY_VALUE.get(value);
    }

    public int value() {
        return value;
    }

    public boolean trigger() {
        return this == LEFT_TRIGGER || this == RIGHT_TRIGGER;
    }

}
