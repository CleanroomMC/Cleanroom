/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

/**
 * Backend-neutral handle representing a bytecode label inside a method body.
 */
public final class LabelRef {

    private int id = -1;

    public LabelRef() { }

    /**
     * Internal id assigned by the active backend emitter. Users should not depend on its value.
     */
    public int id() {
        return id;
    }

    public void assignId(int id) {
        this.id = id;
    }

}
