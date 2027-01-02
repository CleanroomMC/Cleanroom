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

import com.cleanroommc.cleanroom.boot.GameLoader;

/**
 * Picks the name a Minecraft field or method has in this environment.
 */
public final class Mapping {

    private Mapping() { }

    /**
     * @return {@code mcp} when the game runs on MCP names, else {@code srg}
     */
    public static String name(String mcp, String srg) {
        return CleanroomEnvironment.isDeobfuscated() ? mcp : srg;
    }

    /**
     * The name in the class a transformer is given. Call this from the running transformer and don't keep the result in
     * a constant, since the step decides it. Notch names repeat within a class, so check a method's descriptor too.
     *
     * @return {@code notch} in a transformer that runs before the rename, else {@link #name(String, String)}
     */
    public static String name(String mcp, String srg, String notch) {
        return !CleanroomEnvironment.isDeobfuscated() && GameLoader.beforeRename() ? notch : name(mcp, srg);
    }

}
