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
import com.cleanroommc.cleanroom.util.BytesWriter;

record SimpleMarshal<T>(Marshaller<T> marshaller, Unmarshaller<T> unmarshaller) implements Marshal<T> {

    @Override
    public void marshal(BytesWriter out, T value) {
        marshaller.marshal(out, value);
    }

    @Override
    public T unmarshal(BytesReader in) {
        return unmarshaller.unmarshal(in);
    }

}
