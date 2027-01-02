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
 * A failure to marshal or unmarshal a value, or to find or derive the marshal of a type.
 */
public final class MarshalException extends RuntimeException {

    public MarshalException(String message) {
        super(message);
    }

    public MarshalException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * @return {@code cause} when it already is one, so the innermost failure keeps its message
     */
    public static MarshalException wrap(RuntimeException cause, String message) {
        return cause instanceof MarshalException marshal ? marshal : new MarshalException(message, cause);
    }

}
