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

/**
 * The splash's colors as ARGB, picked by the system's light or dark theme.
 *
 * @param track     the empty part of a bar
 * @param committed memory the JVM holds but the game does not use
 */
public record SplashPalette(int background,
        int glow,
        int title,
        int message,
        int detail,
        int faint,
        int track,
        int committed,
        int accent,
        int warning,
        int danger) {

    public static final SplashPalette DARK = new SplashPalette(0xFF0E1116, 0xFF455D74, 0xFFF1F4FA, 0xFFB9C7DB,
            0xFF8998AE, 0xFF6F7D92, 0xFF263448, 0xFF3A4C64, 0xFF8AB9E8, 0xFFE8C38A, 0xFFE88A8A);
    public static final SplashPalette LIGHT = new SplashPalette(0xFFF2F4F7, 0xFFB4C4D6, 0xFF141A23, 0xFF34445A,
            0xFF56657A, 0xFF7B889A, 0xFFD8DFE8, 0xFFBFCBDA, 0xFF2A6AA8, 0xFFB7791F, 0xFFC0392B);
    /**
     * Minecraft's loading screen colors, where the background is the tint over the options background.
     */
    public static final SplashPalette MINECRAFT = new SplashPalette(0xFF404040, 0xFF404040, 0xFFFFFFFF, 0xFFE0E0E0,
            0xFFA0A0A0, 0xFF808080, 0xFF808080, 0xFF5A5A5A, 0xFF80FF80, 0xFFFFFF55, 0xFFFF5555);

    public static SplashPalette of(boolean dark) {
        return dark ? DARK : LIGHT;
    }

    /**
     * {@code color} with its alpha scaled by {@code alpha}, from 0 to 1.
     */
    static int alpha(int color, float alpha) {
        return Math.round(Math.clamp(alpha, 0F, 1F) * (color >>> 24)) << 24 | (color & 0xFFFFFF);
    }

    static float red(int color) {
        return (color >> 16 & 255) / 255F;
    }

    static float green(int color) {
        return (color >> 8 & 255) / 255F;
    }

    static float blue(int color) {
        return (color & 255) / 255F;
    }

    /**
     * The color of the memory meter at {@code ratio} of the maximum.
     */
    int memory(float ratio) {
        return ratio < 0.75F ? accent : ratio < 0.9F ? warning : danger;
    }

}
