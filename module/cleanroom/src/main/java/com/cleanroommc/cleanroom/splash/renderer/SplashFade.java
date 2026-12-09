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
 * One fade on the clock. A slow frame counts as a short one, so it can't skip the fade.
 */
final class SplashFade {

    static final long OUT_MILLIS = 200;
    private static final long MAX_FRAME_MILLIS = 33;

    private final long duration;

    private long frame = -1;
    private long elapsed;

    SplashFade(long duration) {
        this.duration = duration;
    }

    static float easeInOut(float t) {
        t = Math.clamp(t, 0F, 1F);
        return t * t * (3F - 2F * t);
    }

    static long millis() {
        return System.nanoTime() / 1_000_000;
    }

    /**
     * How far the fade is in the frame at {@code now}, from 0 in the first one to 1.
     */
    float step(long now) {
        elapsed += frame < 0 ? 0 : Math.min(now - frame, MAX_FRAME_MILLIS);
        frame = now;
        return easeInOut(elapsed / (float) duration);
    }

    boolean done() {
        return elapsed >= duration;
    }

}
