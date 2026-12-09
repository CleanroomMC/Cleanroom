/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client;

import com.cleanroommc.platformutils.Platform;

import net.minecraft.util.Util;

public final class PlatformHooks {

    private PlatformHooks() { }

    public static Util.EnumOS osType() {
        Platform platform = Platform.current();
        return switch (platform.operatingSystem()) {
            case WINDOWS -> Util.EnumOS.WINDOWS;
            case MAC_OS -> Util.EnumOS.OSX;
            case SOLARIS -> Util.EnumOS.SOLARIS;
            // The BSDs and other Unixes share Linux's desktop tooling, such as xdg-open
            default -> platform.isUnixLike() ? Util.EnumOS.LINUX : Util.EnumOS.UNKNOWN;
        };
    }

}
