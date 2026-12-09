/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod.lifecycle;

/**
 * A step of loading that units run on. Two passes with the same key and payload type are the same pass.
 *
 * @param <T> the payload each unit receives, {@code Void} for none
 */
public class Pass<T> {

    private final Object key;
    private final Class<T> payloadType;

    protected Pass(Object key, Class<T> payloadType) {
        this.key = key;
        this.payloadType = payloadType;
    }

    public static <T> Pass<T> of(String name, Class<T> payloadType) {
        return new Pass<>(name, payloadType);
    }

    public final Class<T> payloadType() {
        return payloadType;
    }

    @Override
    public final boolean equals(Object other) {
        return other instanceof Pass<?> pass && key.equals(pass.key) && payloadType == pass.payloadType;
    }

    @Override
    public final int hashCode() {
        return 31 * key.hashCode() + payloadType.hashCode();
    }

    @Override
    public String toString() {
        return key instanceof Class<?> type ? type.getSimpleName() : key.toString();
    }

    protected final Object key() {
        return key;
    }

}
