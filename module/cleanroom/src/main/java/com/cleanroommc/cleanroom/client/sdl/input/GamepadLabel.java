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
 * Face-button glyph for the pad's own layout (A vs Cross, etc.).
 */
public enum GamepadLabel {

    UNKNOWN(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_UNKNOWN),
    A(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_A),
    B(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_B),
    X(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_X),
    Y(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_Y),
    CROSS(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_CROSS),
    CIRCLE(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_CIRCLE),
    SQUARE(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_SQUARE),
    TRIANGLE(SDLGamepad.SDL_GAMEPAD_BUTTON_LABEL_TRIANGLE);

    private static final Int2ObjMap<GamepadLabel> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(GamepadLabel::value, Function.identity()));

    private final int value;

    GamepadLabel(int value) {
        this.value = value;
    }

    public static GamepadLabel of(int value) {
        return BY_VALUE.getOrDefault(value, UNKNOWN);
    }

    public int value() {
        return value;
    }

}
