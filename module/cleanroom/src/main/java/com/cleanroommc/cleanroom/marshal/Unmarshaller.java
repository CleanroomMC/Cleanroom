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

import com.cleanroommc.cleanroom.util.BytesReader;

/**
 * Reads a value back from bytes. {@link Marshal} also writes it.
 */
@FunctionalInterface
public interface Unmarshaller<T> {

    T unmarshal(BytesReader in);

    /**
     * @throws MarshalException when {@code bytes} don't hold exactly one value
     */
    default T fromBytes(byte[] bytes) {
        BytesReader in = new BytesReader(bytes);
        try {
            T value = unmarshal(in);
            in.expectEnd();
            return value;
        } catch (RuntimeException e) {
            throw MarshalException.wrap(e, "Unmarshalling failed at byte " + in.position());
        }
    }

}
