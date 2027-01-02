/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.splash;

/**
 * @param secondary the step of work running beside {@code details}, or empty
 * @param progress  from 0 to 1, or -1 when there is no count
 * @param booted    whether boot has handed over to Minecraft, so an intro still playing gives way to the status
 * @param taskbar   whether the taskbar shows {@code progress} once booted, or only that the game is loading
 */
public record SplashState(String title,
        String message,
        String details,
        String secondary,
        float progress,
        boolean booted,
        boolean taskbar,
        Usage usage) {

    /**
     * @param cpu how busy the game keeps the cores it may use, from 0 to 1, or -1 when unknown
     */
    public record Usage(long memoryUsed, long memoryCommitted, long memoryMax, float cpu) {

        public static final Usage UNKNOWN = new Usage(0, 0, 0, -1);

    }

}
