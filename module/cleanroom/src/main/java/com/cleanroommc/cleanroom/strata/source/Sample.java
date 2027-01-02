/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.cleanroom.util.Namespaced;

import java.io.IOException;
import java.util.Objects;

/**
 * @param name   the file's name inside {@code stratum}'s source
 * @param legacy whether the file was found at its 1.12 location, so it keeps Forge's condition rules
 */
public record Sample(Namespaced id, Stratum stratum, String name, boolean legacy) implements Named {

    public byte[] read() throws IOException {
        return Objects.requireNonNull(stratum.source()).read(name);
    }

    /**
     * The file and its source, for logs.
     */
    public String file() {
        return name + " of '" + stratum.name() + "'";
    }

    @Override
    public String toString() {
        return id + " (from " + stratum.name() + ")";
    }

}
