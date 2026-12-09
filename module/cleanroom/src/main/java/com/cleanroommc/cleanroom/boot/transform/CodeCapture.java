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
 * Reusable opaque handle holding instructions lifted from one method via {@link MethodEditor.BetweenBuilder#liftTo}
 * so they can be emitted into another method with {@link CodeEmitter#emitCapture(CodeCapture)}.
 */
public final class CodeCapture {

    private Object storage;
    private int size;

    public CodeCapture() { }

    public boolean isEmpty() {
        return size == 0;
    }

    public int size() {
        return size;
    }

    public void clear() {
        storage = null;
        size = 0;
    }

    public void storeInternal(Object storage, int size) {
        this.storage = storage;
        this.size = size;
    }

    public Object storageInternal() {
        return storage;
    }

}
