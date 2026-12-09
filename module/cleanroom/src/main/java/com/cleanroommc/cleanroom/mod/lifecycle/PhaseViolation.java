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

import org.jspecify.annotations.Nullable;

/**
 * A mod touched a {@link Zone} outside the window in which its caller may.
 */
public final class PhaseViolation extends IllegalStateException {

    private final @Nullable String mod;
    private final String zone;
    private final String phase;
    private final String window;

    PhaseViolation(@Nullable String mod, String zone, String phase, String window, String what) {
        super((mod == null ? "Code outside any mod" : "Mod '" + mod + "'") + " " + what + " " + zone + " during "
                        + phase + ". " + window);
        this.mod = mod;
        this.zone = zone;
        this.phase = phase;
        this.window = window;
    }

    /**
     * The id of the mod whose unit touched the zone, else null.
     */
    public @Nullable String mod() {
        return mod;
    }

    public String zone() {
        return zone;
    }

    /**
     * The pass running when the zone was touched, or where loading stood.
     */
    public String phase() {
        return phase;
    }

    /**
     * When the touch is allowed.
     */
    public String window() {
        return window;
    }

}
