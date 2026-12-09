/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.util.Util;

import java.util.Queue;
import java.util.concurrent.FutureTask;

/**
 * Runs what other threads queued on a server after its last tick. The client waits for such a task when it leaves a
 * world, so one that never runs freezes the game.
 */
public final class ServerTasks {

    private static final Logger LOGGER = LogManager.getLogger("Cleanroom");

    private ServerTasks() { }

    public static void finish(Queue<FutureTask<?>> tasks) {
        synchronized (tasks) {
            FutureTask<?> task;
            while ((task = tasks.poll()) != null) {
                Util.runTask(task, LOGGER);
            }
        }
    }

}
