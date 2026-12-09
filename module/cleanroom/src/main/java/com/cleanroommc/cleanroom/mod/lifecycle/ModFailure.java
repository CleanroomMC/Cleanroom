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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;

/**
 * A unit that threw. Other failures of the same pass are suppressed on the first.
 */
public final class ModFailure extends RuntimeException {

    private final ModDescriptor mod;
    private final Pass<?> pass;

    public ModFailure(ModDescriptor mod, Pass<?> pass, Throwable cause) {
        super(mod.name() + " (" + mod.id() + ") failed in " + pass, cause);
        this.mod = mod;
        this.pass = pass;
    }

    public ModDescriptor mod() {
        return mod;
    }

    /**
     * The pass of the unit that threw, which is a derived pass when the unit was on one.
     */
    public Pass<?> pass() {
        return pass;
    }

}
