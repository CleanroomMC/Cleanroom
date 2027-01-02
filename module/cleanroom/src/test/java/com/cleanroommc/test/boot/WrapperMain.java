/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.boot;

/**
 * A launcher's wrapper main class, as Prism, MultiMC and the relauncher start the game through one.
 * Prism and MultiMC ask the system class loader for the game's main class, and the relauncher asks its own loader.
 */
public final class WrapperMain {

    private WrapperMain() { }

    public static void main(String[] args) throws ReflectiveOperationException {
        ClassLoader loader = Boolean.getBoolean("test.wrapper.system")
                ? ClassLoader.getSystemClassLoader()
                : WrapperMain.class.getClassLoader();
        Class.forName("com.cleanroommc.cleanroom.boot.Main", true, loader)
                .getMethod("main", String[].class)
                .invoke(null, (Object) args);
    }

}
