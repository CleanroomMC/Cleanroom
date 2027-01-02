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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MarshalTest {

    @Test
    void leftoverBytesAreRefused() {
        byte[] leftover = new BytesWriter().varSignedInt(1).varSignedInt(2).toArray();

        assertThatThrownBy(() -> Marshals.INT.fromBytes(leftover)).isInstanceOf(MarshalException.class);
    }

    @Test
    void malformedValuesBecomeMarshalExceptions() {
        byte[] badUri = Marshals.TEXT.toBytes("not a uri");
        byte[] emptyInteger = Marshals.BYTES.toBytes(new byte[0]);

        assertThatThrownBy(() -> Marshals.URI.fromBytes(badUri)).isInstanceOf(MarshalException.class);
        assertThatThrownBy(() -> Marshals.BIG_INTEGER.fromBytes(emptyInteger)).isInstanceOf(MarshalException.class);
        assertThatThrownBy(() -> Marshals.LONG.fromBytes(new byte[0])).isInstanceOf(MarshalException.class);
        assertThatThrownBy(() -> Marshals.URI.toBytes(null)).isInstanceOf(MarshalException.class);
    }

}
