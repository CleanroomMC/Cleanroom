/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.config;

import net.minecraftforge.common.config.Config;

@Config(modid = "cleanroom", name = "cleanroom/client", side = Config.Side.CLIENT)
public final class ClientConfig {

    public static int openGlVersionMajor = 4;
    public static int openGlVersionMinor = 6;
    public static boolean openGlCompatProfile = true;
    @Config.Comment("Enable KHR_debug in the OpenGL context for advanced debugging.")
    public static boolean openGlDebugContext = false;
    public static boolean windowStartMaximized = false;
    @Config.Comment("Replace exclusive fullscreen with borderless fullscreen.")
    public static boolean windowBorderlessReplacesFullscreen = false;
    @Config.Comment("Windows only. Grow a borderless window's height by 1 to stop it flickering when it loses focus.")
    public static boolean windowBorderlessWindowsCompatibility = true;
    @Config.Comment("Show a system notification once loading finishes, if the game is in the background.")
    public static boolean notifyWhenLoaded = true;
    public static WindowsStyles windowsStyles = new WindowsStyles();

    private ClientConfig() { }

    public static final class WindowsStyles {

        @Config.Comment("Use immersive dark mode, following the Windows theme.")
        public boolean useImmersiveDarkMode = true;
        @Config.Comment("Backdrop type [0:auto 1:none 2:mica 3:acrylic 4:tabbed]") public int systemBackdropType;
        @Config.Comment("Window corner type [0:default 1:do_not_round 2:round 3:round_small]") public int windowCorner;
        @Config.Comment("Use the default border.") public boolean useDefaultBorder = true;
        @Config.Comment("Hide the window border.") public boolean hideWindowBorder;
        @Config.Comment("Window border color [RGB hex in int]") public int borderColor;
        @Config.Comment("Use the default caption color.") public boolean useDefaultCaption = true;
        @Config.Comment("Window caption color [RGB hex in int]") public int captionColor;
        @Config.Comment("Use the default text color.") public boolean useDefaultText = true;
        @Config.Comment("Window text color [RGB hex in int]") public int textColor;
        @Config.Comment("Show loading progress on the Windows taskbar.")
        public boolean updateWindowsTaskbarProgress = true;
        @Config.Comment("Don't flash the taskbar once loading finishes.")
        public boolean disableFlashAfterLoaded = false;

    }

}
