/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import org.jspecify.annotations.Nullable;

/**
 * The entry name {@code assets/<namespace>/<path>}, hashed as its {@link String} would be from the parts' own cached
 * hashes. An index looks it up without the name being built, and {@link #toString} builds it once for anything else.
 */
public final class AssetName {

    static final String PREFIX = "assets/";
    private static final int PREFIX_HASH = PREFIX.hashCode();

    final String namespace;
    final String path;
    private final int hash;

    private @Nullable String name;

    public AssetName(String namespace, String path) {
        this.namespace = namespace;
        this.path = path;
        int hash = PREFIX_HASH * power(namespace.length()) + namespace.hashCode();
        this.hash = (hash * 31 + '/') * power(path.length()) + path.hashCode();
    }

    /**
     * 31 to the {@code exponent}, as {@code String.hashCode} scales a prefix by each char after it.
     */
    private static int power(int exponent) {
        int result = 1;
        int base = 31;
        while (exponent != 0) {
            if ((exponent & 1) != 0) {
                result *= base;
            }
            base *= base;
            exponent >>>= 1;
        }
        return result;
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AssetName other
                && hash == other.hash
                && namespace.equals(other.namespace)
                && path.equals(other.path);
    }

    @Override
    public String toString() {
        String name = this.name;
        if (name == null) {
            this.name = name = PREFIX + namespace + '/' + path;
        }
        return name;
    }

}
