/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.util.Keyed;

import org.jspecify.annotations.Nullable;

/**
 * A byte-stage step, for Cleanroom's own built-ins and the legacy {@code IClassTransformer} bridge only.
 * Byte steps can run concurrently. By default, legacy transformers without a concurrency verdict share a lock.
 * {@code Transforms.serial} can bypass it to avoid a deadlock or a long wait.
 */
public interface ByteTransformer extends Keyed {

    /**
     * Called each time a class's bytes go through the byte stage. Mixin reads, {@code runTransformers} and concurrent
     * loads can send the same class through this stage more than once.
     */
    boolean handles(ClassTarget target);

    /**
     * Returns {@code bytes} itself when nothing changed.
     *
     * @param className the internal runtime name
     */
    byte[] transform(String className, byte[] bytes);

    /**
     * What the output depends on besides the input bytes and the {@code cleanroom}, {@code mods} and {@code classes}
     * instance inputs. A step with a signature is pure, so the class cache can stand output stored at an earlier launch
     * in for running it.
     *
     * @return null when the output depends on anything else, such as state set while the game loads
     */
    default @Nullable String signature() {
        return null;
    }

    /**
     * Whether the step also runs on classes under a transformer exclusion.
     */
    default boolean ignoresExclusions() {
        return false;
    }

    /**
     * Where a byte step runs, in order. Within a band steps sort by number, then registration order.
     */
    enum Band {

        BEFORE_MIXIN,
        MIXIN,
        AFTER_MIXIN,
        LAST

    }

}
