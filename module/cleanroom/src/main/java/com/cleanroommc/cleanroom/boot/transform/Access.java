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

import com.cleanroommc.cleanroom.util.BitFlags;

/**
 * JVM class, field, and method access flag constants and bit-manipulation helpers backed by {@link BitFlags}.
 */
public final class Access {

    public static final int PUBLIC = 0x0001;
    public static final int PRIVATE = 0x0002;
    public static final int PROTECTED = 0x0004;
    public static final int STATIC = 0x0008;
    public static final int FINAL = 0x0010;
    public static final int SUPER = 0x0020;
    public static final int SYNCHRONIZED = 0x0020;
    public static final int VOLATILE = 0x0040;
    public static final int BRIDGE = 0x0040;
    public static final int TRANSIENT = 0x0080;
    public static final int VARARGS = 0x0080;
    public static final int NATIVE = 0x0100;
    public static final int INTERFACE = 0x0200;
    public static final int ABSTRACT = 0x0400;
    public static final int STRICT = 0x0800;
    public static final int SYNTHETIC = 0x1000;
    public static final int ANNOTATION = 0x2000;
    public static final int ENUM = 0x4000;
    public static final int MANDATED = 0x8000;
    public static final int MODULE = 0x8000;
    public static final int VISIBILITY_MASK = PUBLIC | PRIVATE | PROTECTED;

    private Access() { }

    public static boolean isPublic(int flags) {
        return BitFlags.hasAny(flags, PUBLIC);
    }

    public static boolean isPrivate(int flags) {
        return BitFlags.hasAny(flags, PRIVATE);
    }

    public static boolean isProtected(int flags) {
        return BitFlags.hasAny(flags, PROTECTED);
    }

    public static boolean isPackagePrivate(int flags) {
        return BitFlags.hasNone(flags, VISIBILITY_MASK);
    }

    public static boolean isStatic(int flags) {
        return BitFlags.hasAny(flags, STATIC);
    }

    public static boolean isFinal(int flags) {
        return BitFlags.hasAny(flags, FINAL);
    }

    public static boolean isSynchronized(int flags) {
        return BitFlags.hasAny(flags, SYNCHRONIZED);
    }

    public static boolean isVolatile(int flags) {
        return BitFlags.hasAny(flags, VOLATILE);
    }

    public static boolean isBridge(int flags) {
        return BitFlags.hasAny(flags, BRIDGE);
    }

    public static boolean isNative(int flags) {
        return BitFlags.hasAny(flags, NATIVE);
    }

    public static boolean isInterface(int flags) {
        return BitFlags.hasAny(flags, INTERFACE);
    }

    public static boolean isAbstract(int flags) {
        return BitFlags.hasAny(flags, ABSTRACT);
    }

    public static boolean isSynthetic(int flags) {
        return BitFlags.hasAny(flags, SYNTHETIC);
    }

    public static boolean isAnnotation(int flags) {
        return BitFlags.hasAny(flags, ANNOTATION);
    }

    public static boolean isEnum(int flags) {
        return BitFlags.hasAny(flags, ENUM);
    }

    public static int withPublic(int flags) {
        return BitFlags.replace(flags, VISIBILITY_MASK, PUBLIC);
    }

    public static int withProtected(int flags) {
        return BitFlags.replace(flags, VISIBILITY_MASK, PROTECTED);
    }

    public static int withPrivate(int flags) {
        return BitFlags.replace(flags, VISIBILITY_MASK, PRIVATE);
    }

    public static int withPackagePrivate(int flags) {
        return BitFlags.clear(flags, VISIBILITY_MASK);
    }

    public static int add(int flags, int toAdd) {
        return BitFlags.set(flags, toAdd);
    }

    public static int remove(int flags, int toRemove) {
        return BitFlags.clear(flags, toRemove);
    }

}
