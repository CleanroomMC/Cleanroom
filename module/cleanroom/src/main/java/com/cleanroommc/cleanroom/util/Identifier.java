/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import java.util.Locale;

/**
 * A lowercase {@code namespace:path} name. It takes any characters, because mods ship files with names such as
 * {@code gear_wood _1.json}.
 */
public record Identifier(String namespace, String path) implements Namespaced {

    public Identifier {
        namespace = namespace.isEmpty() ? "minecraft" : namespace.toLowerCase(Locale.ROOT);
        path = path.toLowerCase(Locale.ROOT);
    }

    /**
     * The identifier with the name of any other kind of id.
     */
    public static Identifier of(Namespaced id) {
        return id instanceof Identifier identifier ? identifier : new Identifier(id.namespace(), id.path());
    }

    /**
     * Reads {@code namespace:path}. An omitted or empty namespace defaults to {@code minecraft}.
     */
    public static Identifier parse(String id) {
        int colon = id.indexOf(':');
        return colon < 0
                ? new Identifier("minecraft", id)
                : new Identifier(id.substring(0, colon), id.substring(colon + 1));
    }

    /**
     * A {@code ResourceLocation} with the same namespace and path is equal too, so each finds the other's map entry.
     */
    @Override
    public boolean equals(Object other) {
        return other instanceof Identifier id
                ? namespace.equals(id.namespace) && path.equals(id.path)
                : other instanceof Namespaced && other.equals(this);
    }

    @Override
    public int hashCode() {
        return 31 * namespace.hashCode() + path.hashCode();
    }

    @Override
    public String toString() {
        return namespace + ':' + path;
    }

}
