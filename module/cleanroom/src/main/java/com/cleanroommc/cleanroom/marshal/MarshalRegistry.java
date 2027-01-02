/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.marshal;

/**
 * Receives custom defaults during the mod loader's {@code MarshalRegistryEvent}.
 */
public interface MarshalRegistry {

    /**
     * Registers a default before the type is derived. The first registration wins.
     *
     * @return the effective default, including any earlier registration
     * @throws IllegalStateException after derivation or outside the registration window
     */
    <T> Marshal<T> register(Class<T> type, Marshal<T> marshal);

    default <T> Marshal<T> register(Class<T> type, Marshaller<T> writer, Unmarshaller<T> reader) {
        return register(type, Marshal.of(writer, reader));
    }

}
