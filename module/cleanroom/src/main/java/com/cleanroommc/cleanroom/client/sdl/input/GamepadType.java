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
 * SDL's idea of which family a pad belongs to.
 */
public enum GamepadType {

    UNKNOWN(SDLGamepad.SDL_GAMEPAD_TYPE_UNKNOWN),
    STANDARD(SDLGamepad.SDL_GAMEPAD_TYPE_STANDARD),
    XBOX360(SDLGamepad.SDL_GAMEPAD_TYPE_XBOX360),
    XBOXONE(SDLGamepad.SDL_GAMEPAD_TYPE_XBOXONE),
    PS3(SDLGamepad.SDL_GAMEPAD_TYPE_PS3),
    PS4(SDLGamepad.SDL_GAMEPAD_TYPE_PS4),
    PS5(SDLGamepad.SDL_GAMEPAD_TYPE_PS5),
    NINTENDO_SWITCH_PRO(SDLGamepad.SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_PRO),
    NINTENDO_SWITCH_JOYCON_LEFT(SDLGamepad.SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_LEFT),
    NINTENDO_SWITCH_JOYCON_RIGHT(SDLGamepad.SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_RIGHT),
    NINTENDO_SWITCH_JOYCON_PAIR(SDLGamepad.SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_PAIR),
    GAMECUBE(SDLGamepad.SDL_GAMEPAD_TYPE_GAMECUBE);

    private static final Int2ObjMap<GamepadType> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(GamepadType::value, Function.identity()));

    private final int value;

    GamepadType(int value) {
        this.value = value;
    }

    public static GamepadType of(int value) {
        return BY_VALUE.getOrDefault(value, UNKNOWN);
    }

    public int value() {
        return value;
    }

}
