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

import java.util.Objects;

/**
 * Helpers for running code on a single <b>physical</b> side.
 * <p>
 * {@link #onClient(Runnable)} runs on physical clients (singleplayer/LAN).
 * {@link #onServer(Runnable)} runs on dedicated servers only.
 * <p>
 * Pass an inline lambda or method reference directly.
 * {@snippet lang = java:
 * Sided.onClient(() -> Minecraft.getMinecraft().displayGuiScreen(new ExampleScreen()));
 * Sided.onServer(this::dedicatedOnly);
 * }
 */
public final class Sided {

    private Sided() { }

    /**
     * Runs {@code action} when running on a physical client (singleplayer/LAN).
     */
    public static void onClient(Runnable action) {
        if (CleanroomEnvironment.side().isClient()) {
            Objects.requireNonNull(action, "action").run();
        }
    }

    /**
     * Runs {@code action} when running on a physical dedicated server.
     */
    public static void onServer(Runnable action) {
        if (CleanroomEnvironment.side().isServer()) {
            Objects.requireNonNull(action, "action").run();
        }
    }

}
