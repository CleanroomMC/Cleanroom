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
 * SDL gamepad buttons, face-neutral ({@code SOUTH} is A on Xbox and Cross on PlayStation).
 */
public enum GamepadButton {

    SOUTH(SDLGamepad.SDL_GAMEPAD_BUTTON_SOUTH),
    EAST(SDLGamepad.SDL_GAMEPAD_BUTTON_EAST),
    WEST(SDLGamepad.SDL_GAMEPAD_BUTTON_WEST),
    NORTH(SDLGamepad.SDL_GAMEPAD_BUTTON_NORTH),
    BACK(SDLGamepad.SDL_GAMEPAD_BUTTON_BACK),
    GUIDE(SDLGamepad.SDL_GAMEPAD_BUTTON_GUIDE),
    START(SDLGamepad.SDL_GAMEPAD_BUTTON_START),
    LEFT_STICK(SDLGamepad.SDL_GAMEPAD_BUTTON_LEFT_STICK),
    RIGHT_STICK(SDLGamepad.SDL_GAMEPAD_BUTTON_RIGHT_STICK),
    LEFT_SHOULDER(SDLGamepad.SDL_GAMEPAD_BUTTON_LEFT_SHOULDER),
    RIGHT_SHOULDER(SDLGamepad.SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER),
    DPAD_UP(SDLGamepad.SDL_GAMEPAD_BUTTON_DPAD_UP),
    DPAD_DOWN(SDLGamepad.SDL_GAMEPAD_BUTTON_DPAD_DOWN),
    DPAD_LEFT(SDLGamepad.SDL_GAMEPAD_BUTTON_DPAD_LEFT),
    DPAD_RIGHT(SDLGamepad.SDL_GAMEPAD_BUTTON_DPAD_RIGHT),
    MISC1(SDLGamepad.SDL_GAMEPAD_BUTTON_MISC1),
    RIGHT_PADDLE1(SDLGamepad.SDL_GAMEPAD_BUTTON_RIGHT_PADDLE1),
    LEFT_PADDLE1(SDLGamepad.SDL_GAMEPAD_BUTTON_LEFT_PADDLE1),
    RIGHT_PADDLE2(SDLGamepad.SDL_GAMEPAD_BUTTON_RIGHT_PADDLE2),
    LEFT_PADDLE2(SDLGamepad.SDL_GAMEPAD_BUTTON_LEFT_PADDLE2),
    TOUCHPAD(SDLGamepad.SDL_GAMEPAD_BUTTON_TOUCHPAD),
    MISC2(SDLGamepad.SDL_GAMEPAD_BUTTON_MISC2),
    MISC3(SDLGamepad.SDL_GAMEPAD_BUTTON_MISC3),
    MISC4(SDLGamepad.SDL_GAMEPAD_BUTTON_MISC4),
    MISC5(SDLGamepad.SDL_GAMEPAD_BUTTON_MISC5),
    MISC6(SDLGamepad.SDL_GAMEPAD_BUTTON_MISC6);

    private static final Int2ObjMap<GamepadButton> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(GamepadButton::value, Function.identity()));

    private final int value;

    GamepadButton(int value) {
        this.value = value;
    }

    public static GamepadButton of(int value) {
        return BY_VALUE.get(value);
    }

    public int value() {
        return value;
    }

}
