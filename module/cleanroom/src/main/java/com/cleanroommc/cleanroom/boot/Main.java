/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.bedrock.LibraryLoader;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * With {@code -Djava.system.class.loader} the library loader defines it, and boots up Cleanroom.
 * Otherwise, the built-in app loader defines it, and hands off to the library loader's copy.
 */
public final class Main {

    private Main() { }

    public static void main(String[] args) throws Throwable {
        ClassLoader own = Main.class.getClassLoader();
        // -Djava.system.class.loader route
        if (own instanceof LibraryLoader loader) {
            Boot.start(args, loader.gameClasspath(), loader.classpath(), loader::owns);
            return;
        }
        ClassLoader loader = ClassLoader.getSystemClassLoader() instanceof LibraryLoader system
                ? system
                : new LibraryLoader(own);
        MethodHandles.publicLookup()
                .findStatic(Class.forName(Main.class.getName(), true, loader), "main", MethodType.methodType(void.class,
                                String[].class))
                .invokeExact(args);
    }

}
