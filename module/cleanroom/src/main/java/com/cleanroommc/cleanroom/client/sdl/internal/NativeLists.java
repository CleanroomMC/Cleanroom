/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.internal;

import com.cleanroommc.vectra.api.list.objs.ObjList;

import org.lwjgl.PointerBuffer;
import org.lwjgl.sdl.SDLStdinc;

import java.nio.IntBuffer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.LongFunction;

/**
 * Copies an array that SDL hands out into a list, then frees the array. A {@code null} array gives an empty list.
 */
public final class NativeLists {

    private NativeLists() { }

    public static <T> ObjList<T> ids(IntBuffer ids, IntFunction<T> map) {
        if (ids == null) {
            return ObjList.of();
        }
        try {
            ObjList.Builder<T> values = ObjList.builder(ids.remaining());
            while (ids.hasRemaining()) {
                values.add(map.apply(ids.get()));
            }
            return values.build();
        } finally {
            SDLStdinc.SDL_free(ids.rewind());
        }
    }

    /**
     * Leaves out the entries that {@code wrap} or {@code map} answer {@code null} for.
     */
    public static <S, T> ObjList<T> pointers(PointerBuffer pointers, LongFunction<S> wrap, Function<S, T> map) {
        if (pointers == null) {
            return ObjList.of();
        }
        try {
            ObjList.Builder<T> values = ObjList.builder(pointers.remaining());
            while (pointers.hasRemaining()) {
                S source = wrap.apply(pointers.get());
                T value = source == null ? null : map.apply(source);
                if (value != null) {
                    values.add(value);
                }
            }
            return values.build();
        } finally {
            SDLStdinc.SDL_free(pointers.rewind());
        }
    }

}
