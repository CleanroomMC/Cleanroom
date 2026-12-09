/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.util.Namespaced;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;

import net.minecraft.world.biome.Biome;

import java.util.Map;

public final class DebugOverlayHooks {

    private static final Map<Biome, String> BIOME_DISPLAY_NAMES = new Reference2ObjectOpenHashMap<>();

    private DebugOverlayHooks() { }

    /**
     * Mod name wins over mod id here (e.g. Biomes O' Plenty > biomesoplenty)
     */
    public static String formatBiome(Biome biome) {
        return BIOME_DISPLAY_NAMES.computeIfAbsent(biome, DebugOverlayHooks::computeBiomeDisplayName);
    }

    private static String computeBiomeDisplayName(Biome biome) {
        Namespaced name = biome.getRegistryName();
        if (name == null) {
            return biome.getBiomeName();
        }
        ModDescriptor mod = Mods.get(name.namespace());
        String owner = mod != null ? mod.name() : name.namespace();
        return biome.getBiomeName() + " (" + owner + ")";
    }

}
