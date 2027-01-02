/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.mod.lifecycle.Zone;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import java.util.ArrayList;
import java.util.List;

/**
 * The shared state Forge's classes hold, as {@link Zone}s. Hooks in Forge's sources check them before each write. Each
 * freezes when loading ends.
 */
public final class Zones {

    private static final List<Zone> ZONES = new ArrayList<>();

    public static final Zone ORE_DICTIONARY = zone("ore dictionary");
    public static final Zone SMELTING = zone("smelting");
    public static final Zone FLUIDS = zone("fluids");
    public static final Zone TILE_ENTITIES = zone("tile entities");
    public static final Zone ENTITIES = zone("entities");
    public static final Zone WORLD_GENERATION = zone("world generation");
    public static final Zone NETWORK = zone("network");
    public static final Zone KEY_BINDINGS = zone("key bindings");
    public static final Zone CRASH_CALLABLES = zone("crash callables");
    public static final Zone MODELS = zone("models");
    public static final Zone RENDERERS = zone("renderers");

    private Zones() { }

    private static Zone zone(String name) {
        Zone zone = new Zone(name, "loading ends");
        ZONES.add(zone);
        return zone;
    }

    /**
     * Freezes every zone and lists what Forge mods wrote after their window.
     */
    static void loaded() {
        ZONES.forEach(Zone::freeze);
        List<String> report = Zone.report();
        if (!report.isEmpty()) {
            CleanroomLog.mods()
                    .info("Mods wrote shared state after its window, which Cleanroom mods may not do:\n  {}",
                            String.join("\n  ", report));
        }
    }

}
