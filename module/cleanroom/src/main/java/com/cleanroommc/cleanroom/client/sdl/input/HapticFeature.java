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

import org.lwjgl.sdl.SDLHaptic;

import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Bits from {@code SDL_GetHapticFeatures}.
 */
public enum HapticFeature {

    CONSTANT(SDLHaptic.SDL_HAPTIC_CONSTANT),
    SINE(SDLHaptic.SDL_HAPTIC_SINE),
    SQUARE(SDLHaptic.SDL_HAPTIC_SQUARE),
    TRIANGLE(SDLHaptic.SDL_HAPTIC_TRIANGLE),
    SAWTOOTH_UP(SDLHaptic.SDL_HAPTIC_SAWTOOTHUP),
    SAWTOOTH_DOWN(SDLHaptic.SDL_HAPTIC_SAWTOOTHDOWN),
    RAMP(SDLHaptic.SDL_HAPTIC_RAMP),
    SPRING(SDLHaptic.SDL_HAPTIC_SPRING),
    DAMPER(SDLHaptic.SDL_HAPTIC_DAMPER),
    INERTIA(SDLHaptic.SDL_HAPTIC_INERTIA),
    FRICTION(SDLHaptic.SDL_HAPTIC_FRICTION),
    LEFTRIGHT(SDLHaptic.SDL_HAPTIC_LEFTRIGHT),
    CUSTOM(SDLHaptic.SDL_HAPTIC_CUSTOM),
    GAIN(SDLHaptic.SDL_HAPTIC_GAIN),
    AUTOCENTER(SDLHaptic.SDL_HAPTIC_AUTOCENTER),
    STATUS(SDLHaptic.SDL_HAPTIC_STATUS),
    PAUSE(SDLHaptic.SDL_HAPTIC_PAUSE);

    private static final Int2ObjMap<HapticFeature> BY_VALUE = Stream.of(values())
            .collect(VectraCollectors.toInt2ObjMap(HapticFeature::value, Function.identity()));

    private final int value;

    HapticFeature(int value) {
        this.value = value;
    }

    public static HapticFeature of(int value) {
        return BY_VALUE.get(value);
    }

    public int value() {
        return value;
    }

}
