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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Every logger Cleanroom writes to, one per area. They all sit under {@code Cleanroom}, so one Log4j2 rule covers them.
 */
public final class CleanroomLog {

    private static final Logger MAIN = LoggerFactory.getLogger("Cleanroom");
    private static final Logger BEDROCK = LoggerFactory.getLogger("Cleanroom.Bedrock");
    private static final Logger BOOT = LoggerFactory.getLogger("Cleanroom.Boot");
    private static final Logger CACHE = LoggerFactory.getLogger("Cleanroom.Cache");
    private static final Logger CHUNK_STORAGE = LoggerFactory.getLogger("Cleanroom.ChunkStorage");
    private static final Logger CLEAN_MIX = LoggerFactory.getLogger("Cleanroom.CleanMix");
    private static final Logger COMPATIBILITY = LoggerFactory.getLogger("Cleanroom.Compatibility");
    private static final Logger CRAFTING = LoggerFactory.getLogger("Cleanroom.Crafting");
    private static final Logger EVENTS = LoggerFactory.getLogger("Cleanroom.Events");
    private static final Logger LABELS = LoggerFactory.getLogger("Cleanroom.Labels");
    private static final Logger MODS = LoggerFactory.getLogger("Cleanroom.Mods");
    private static final Logger PROFILER = LoggerFactory.getLogger("Cleanroom.Profiler");
    private static final Logger SCALA = LoggerFactory.getLogger("Cleanroom.Scala");
    private static final Logger SDL3 = LoggerFactory.getLogger("Cleanroom.SDL3");
    private static final Logger SPLASH = LoggerFactory.getLogger("Cleanroom.Splash");
    private static final Logger STRATA = LoggerFactory.getLogger("Cleanroom.Strata");
    private static final Logger UNIFY = LoggerFactory.getLogger("Cleanroom.Unify");

    private CleanroomLog() { }

    /**
     * For lines that belong to no other area.
     */
    public static Logger main() {
        return MAIN;
    }

    public static Logger bedrock() {
        return BEDROCK;
    }

    public static Logger boot() {
        return BOOT;
    }

    public static Logger cache() {
        return CACHE;
    }

    public static Logger chunkStorage() {
        return CHUNK_STORAGE;
    }

    public static Logger cleanMix() {
        return CLEAN_MIX;
    }

    public static Logger compatibility() {
        return COMPATIBILITY;
    }

    public static Logger crafting() {
        return CRAFTING;
    }

    public static Logger events() {
        return EVENTS;
    }

    public static Logger labels() {
        return LABELS;
    }

    public static Logger mods() {
        return MODS;
    }

    public static Logger profiler() {
        return PROFILER;
    }

    public static Logger scala() {
        return SCALA;
    }

    public static Logger sdl3() {
        return SDL3;
    }

    public static Logger splash() {
        return SPLASH;
    }

    public static Logger strata() {
        return STRATA;
    }

    public static Logger unify() {
        return UNIFY;
    }

}
