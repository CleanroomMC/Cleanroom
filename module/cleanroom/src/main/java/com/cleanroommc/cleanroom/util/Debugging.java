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
import java.util.function.Consumer;

/**
 * Helpers for gating diagnostic and debugging hooks behind JVM system properties.
 */
public final class Debugging {

    private Debugging() { }

    /**
     * Invokes {@code run} when system property {@code systemProperty} is set to {@code "true"} (ignoring case).
     */
    public static void run(String systemProperty, Runnable run) {
        Objects.requireNonNull(systemProperty, "systemProperty");
        Objects.requireNonNull(run, "run");
        if (Boolean.getBoolean(systemProperty)) {
            run.run();
        }
    }

    /**
     * Invokes {@code run} with the property's value when system property {@code systemProperty} is set to a non-blank
     * value other than {@code "false"} (ignoring case).
     */
    public static void runWith(String systemProperty, Consumer<String> run) {
        Objects.requireNonNull(systemProperty, "systemProperty");
        Objects.requireNonNull(run, "run");
        String value = System.getProperty(systemProperty);
        if (value != null && !value.isBlank() && !"false".equalsIgnoreCase(value)) {
            run.accept(value);
        }
    }

}
