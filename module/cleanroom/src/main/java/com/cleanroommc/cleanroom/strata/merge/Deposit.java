/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.merge;

import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.jspecify.annotations.Nullable;

import net.minecraft.util.ResourceLocation;

/**
 * One decoded file or contribution for an id, in the stratum it came from.
 *
 * @param value the decoded entry, or null for a file whose top-level object is {@code {"remove": true}}
 */
public record Deposit<E>(Namespaced id, Stratum source, @Nullable E value) {

    public Deposit {
        id = Identifier.of(id);
    }

    public static <E> Deposit<E> removal(Namespaced id, Stratum source) {
        return new Deposit<>(id, source, null);
    }

    /**
     * {@code id} for a Minecraft or Forge method.
     */
    public static ResourceLocation location(Namespaced id) {
        return id instanceof ResourceLocation location ? location : new ResourceLocation(id.namespace(), id.path());
    }

    public boolean removes() {
        return value == null;
    }

}
