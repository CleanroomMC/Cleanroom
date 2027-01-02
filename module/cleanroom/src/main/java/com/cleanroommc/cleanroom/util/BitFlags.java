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

/**
 * Bitwise flag helpers for {@code int} and {@code long} masks.
 */
public final class BitFlags {

    private BitFlags() { }

    public static boolean has(int flags, int mask) {
        return (flags & mask) == mask;
    }

    public static boolean has(long flags, long mask) {
        return (flags & mask) == mask;
    }

    public static boolean hasAll(int flags, int mask) {
        return (flags & mask) == mask;
    }

    public static boolean hasAll(long flags, long mask) {
        return (flags & mask) == mask;
    }

    public static boolean hasAny(int flags, int mask) {
        return (flags & mask) != 0;
    }

    public static boolean hasAny(long flags, long mask) {
        return (flags & mask) != 0L;
    }

    public static boolean hasNone(int flags, int mask) {
        return (flags & mask) == 0;
    }

    public static boolean hasNone(long flags, long mask) {
        return (flags & mask) == 0L;
    }

    public static int set(int flags, int mask) {
        return flags | mask;
    }

    public static long set(long flags, long mask) {
        return flags | mask;
    }

    public static int or(int a, int b) {
        return a | b;
    }

    public static long or(long a, long b) {
        return a | b;
    }

    public static int clear(int flags, int mask) {
        return flags & ~mask;
    }

    public static long clear(long flags, long mask) {
        return flags & ~mask;
    }

    public static int andNot(int a, int b) {
        return a & ~b;
    }

    public static long andNot(long a, long b) {
        return a & ~b;
    }

    public static int and(int a, int b) {
        return a & b;
    }

    public static long and(long a, long b) {
        return a & b;
    }

    public static int xor(int a, int b) {
        return a ^ b;
    }

    public static long xor(long a, long b) {
        return a ^ b;
    }

    public static int toggle(int flags, int mask) {
        return flags ^ mask;
    }

    public static long toggle(long flags, long mask) {
        return flags ^ mask;
    }

    public static int not(int flags) {
        return ~flags;
    }

    public static long not(long flags) {
        return ~flags;
    }

    public static int nand(int a, int b) {
        return ~(a & b);
    }

    public static long nand(long a, long b) {
        return ~(a & b);
    }

    public static int nor(int a, int b) {
        return ~(a | b);
    }

    public static long nor(long a, long b) {
        return ~(a | b);
    }

    public static int replace(int flags, int clearMask, int setMask) {
        return (flags & ~clearMask) | setMask;
    }

    public static long replace(long flags, long clearMask, long setMask) {
        return (flags & ~clearMask) | setMask;
    }

    public static int with(int flags, int mask, boolean enabled) {
        return enabled ? flags | mask : flags & ~mask;
    }

    public static long with(long flags, long mask, boolean enabled) {
        return enabled ? flags | mask : flags & ~mask;
    }

}
