/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod.lifecycle;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;

/**
 * Follows the passes of the launch order, on the thread that runs them. A derived pass is entered and left with its
 * host. When a pass fails, {@code failed} replaces {@code left} for it and its derived passes.
 */
public interface PassObserver {

    default void entered(Pass<?> pass) { }

    default void left(Pass<?> pass) { }

    /**
     * Called after every mod had its turn, before the pass throws.
     */
    default void failed(Pass<?> pass) { }

    /**
     * Called for every mod in load order at its turn, before its units for the host pass and the passes that ride it.
     */
    default void unitStarted(Pass<?> pass, ModDescriptor mod) { }

    default void unitFailed(Pass<?> pass, ModDescriptor mod, Throwable error) { }

}
