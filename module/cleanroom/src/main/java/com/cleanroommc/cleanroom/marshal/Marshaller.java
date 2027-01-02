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

import com.cleanroommc.cleanroom.util.BytesWriter;

/**
 * Writes a value to bytes. {@link Marshal} also reads it back.
 */
@FunctionalInterface
public interface Marshaller<T> {

    void marshal(BytesWriter out, T value);

    /**
     * @throws MarshalException when {@code value} can't be written
     */
    default byte[] toBytes(T value) {
        BytesWriter out = new BytesWriter();
        try {
            marshal(out, value);
        } catch (RuntimeException e) {
            throw MarshalException.wrap(e, "Marshalling failed at byte " + out.size());
        }
        return out.toArray();
    }

}
