/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.util;

import org.jspecify.annotations.Nullable;

/**
 * What the launch is doing, from boot until the main menu. Boot code and then Minecraft's loading publish it. The splash
 * draws it, and a crash report names it.
 */
public final class LaunchProgress {

    private static volatile State state = new State(Stage.BOOT, Stage.BOOT.text(), "", "", -1, true);
    // The stage's detail and count, which state shows together
    private static String detail = "";
    private static int done;
    private static int total;

    private LaunchProgress() { }

    public static State state() {
        return state;
    }

    /**
     * Moves to {@code stage}. A stage at or before the current one is ignored.
     */
    public static synchronized void stage(Stage stage) {
        if (stage.ordinal() > state.stage().ordinal()) {
            enter(stage);
        }
    }

    public static synchronized void detail(String detail) {
        LaunchProgress.detail = detail;
        publishCount();
    }

    /**
     * Pool threads may report out of order, so a lower count is ignored unless it restarts at 0.
     */
    public static synchronized void progress(int done, int total) {
        if (done == 0 || total != LaunchProgress.total || done > LaunchProgress.done) {
            LaunchProgress.done = done;
            LaunchProgress.total = total;
            publishCount();
        }
    }

    /**
     * Minecraft's loading, once boot is done.
     *
     * @param message   the loading phase, or null to keep the current message
     * @param detail    the client thread's current step
     * @param secondary the step of work running beside it, or empty
     * @param progress  how far the whole load is, from 0 to 1
     * @param taskbar   whether the taskbar shows {@code progress}, or only that the game is loading
     */
    public static synchronized void loading(@Nullable String message, String detail, String secondary, float progress,
            boolean taskbar) {
        state = new State(Stage.LOADING, message == null ? state.message() : message, detail, secondary, progress,
                taskbar);
    }

    /**
     * Back to the first stage, for a boot that runs again.
     */
    public static synchronized void restart() {
        enter(Stage.BOOT);
    }

    private static void enter(Stage stage) {
        detail = "";
        done = 0;
        total = 0;
        state = new State(stage, stage.text(), "", "", -1, true);
    }

    private static void publishCount() {
        String count = total > 0 ? done + "/" + total : "";
        String shown = count.isEmpty() || detail.isEmpty() ? detail + count : detail + " (" + count + ")";
        State current = state;
        state = new State(current.stage(), current.message(), shown, "", total > 0 ? (float) done / total : -1,
                current.taskbar());
    }

    public enum Stage {

        BOOT("Starting Cleanroom"),
        LOCATE("Finding mods"),
        READ("Reading mods"),
        FILE_DIRECTOR("Installing mods from File Director"),
        EXPAND("Unpacking nested mods"),
        INDEX("Indexing mods"),
        LOADER("Preparing the game loader"),
        EARLY_PRIMERS("Running early primers"),
        COREMODS("Loading coremods"),
        LATE_PRIMERS("Running late primers"),
        MINECRAFT("Starting Minecraft"),
        LOADING("Loading Minecraft");

        private final String text;

        Stage(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }

    }

    /**
     * @param secondary the step of work running beside {@code detail}, such as Strata's model and sprite load
     * @param progress  from 0 to 1, or -1 when there is no count
     * @param taskbar   whether the taskbar shows {@code progress} once Minecraft loads
     */
    public record State(Stage stage, String message, String detail, String secondary, float progress, boolean taskbar)
    { }

}
