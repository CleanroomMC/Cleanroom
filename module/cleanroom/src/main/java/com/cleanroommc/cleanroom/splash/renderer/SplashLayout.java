/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.splash.renderer;

public final class SplashLayout {

    public static final int WIDTH = 720;
    public static final int HEIGHT = 360;
    public static final float SCREEN_PERCENTAGE = 0.35F;
    public static final boolean ENABLE_GLOW = false;
    /**
     * Draws the splash like Minecraft's loading screens, on the options background with its grey and green bar.
     */
    public static final boolean MINECRAFT_STYLE = "minecraft".equals(System.getProperty("cleanroom.splash.style"));

    private SplashLayout() { }

    /**
     * Where the layout goes in a window of another shape, in pixels.
     *
     * @param scale pixels per layout unit
     */
    public record Letterbox(int x, int y, int width, int height, float scale) {

        public static Letterbox of(int windowWidth, int windowHeight) {
            float scale = Math.min((float) windowWidth / WIDTH, (float) windowHeight / HEIGHT);
            int width = Math.round(WIDTH * scale);
            int height = Math.round(HEIGHT * scale);
            return new Letterbox((windowWidth - width) / 2, (windowHeight - height) / 2, width, height, scale);
        }

    }

}
