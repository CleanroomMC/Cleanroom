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

import org.lwjgl.sdl.SDLPen;

import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Axes a drawing tablet reports.
 */
public enum PenAxis {

    PRESSURE(SDLPen.SDL_PEN_AXIS_PRESSURE),
    X_TILT(SDLPen.SDL_PEN_AXIS_XTILT),
    Y_TILT(SDLPen.SDL_PEN_AXIS_YTILT),
    DISTANCE(SDLPen.SDL_PEN_AXIS_DISTANCE),
    ROTATION(SDLPen.SDL_PEN_AXIS_ROTATION),
    SLIDER(SDLPen.SDL_PEN_AXIS_SLIDER),
    TANGENTIAL_PRESSURE(SDLPen.SDL_PEN_AXIS_TANGENTIAL_PRESSURE);

    private static final Int2ObjMap<PenAxis> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(PenAxis::value, Function.identity()));

    private final int value;

    PenAxis(int value) {
        this.value = value;
    }

    public static PenAxis of(int value) {
        return BY_VALUE.get(value);
    }

    public int value() {
        return value;
    }

}
