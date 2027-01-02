/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.registry;

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.event.FMLModIdMappingEvent;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.GameData;
import net.minecraftforge.registries.ObjectHolderRegistry;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Hooks called from Forge's registry code.
 */
public final class RegistryHooks {

    private RegistryHooks() { }

    /**
     * Finishes an injection early when the snapshot matches the registries already in place. It does for a client that
     * joins a server running the same pack, and for a world saved with the same ids. The remap event still fires, with
     * no remaps, and object holders still pick up what mods registered after the registry events.
     * <p>
     * A snapshot only holds the registries that are saved or synced. When the injection also merges the frozen
     * registries, it resets every other registry except the recipes to its frozen state, so those must already be
     * frozen. The recipes are Strata's, which installed the world's own before its data loads.
     *
     * @param frozen the frozen registries when the injection also merges them, otherwise null
     * @return whether the injection is done
     */
    public static boolean injectUnchanged(Map<ResourceLocation, ForgeRegistry.Snapshot> snapshot,
            Map<ResourceLocation, ? extends ForgeRegistry<?>> active,
            @Nullable Map<ResourceLocation, ? extends ForgeRegistry<?>> frozen) {
        for (Map.Entry<ResourceLocation, ForgeRegistry.Snapshot> entry : snapshot.entrySet()) {
            ForgeRegistry<?> registry = active.get(entry.getKey());
            if (registry == null || !same(entry.getValue(), registry.makeSnapshot())) {
                return false;
            }
            if (frozen != null) {
                ForgeRegistry<?> frozenRegistry = frozen.get(entry.getKey());
                if (frozenRegistry == null || !same(entry.getValue(), frozenRegistry.makeSnapshot())) {
                    return false;
                }
            }
        }
        if (frozen != null) {
            for (Map.Entry<ResourceLocation, ? extends ForgeRegistry<?>> entry : active.entrySet()) {
                ForgeRegistry<?> frozenRegistry = frozen.get(entry.getKey());
                if (!snapshot.containsKey(entry.getKey())
                        && !entry.getKey().equals(GameData.RECIPES)
                        && (frozenRegistry == null
                                || !same(frozenRegistry.makeSnapshot(), entry.getValue().makeSnapshot()))) {
                    return false;
                }
            }
        }
        CleanroomLog.main().info("Registry data matches this instance, skipping the remap");
        Map<ResourceLocation, Map<ResourceLocation, Integer[]>> remaps = new HashMap<>();
        snapshot.keySet().forEach(name -> remaps.put(name, Collections.emptyMap()));
        ForgeLifecycle.current().remap(new FMLModIdMappingEvent(remaps, false));
        ObjectHolderRegistry.INSTANCE.applyObjectHolders();
        return true;
    }

    /**
     * A snapshot with dummies never matches, because applying it marks entries as dummies.
     */
    private static boolean same(ForgeRegistry.Snapshot remote, ForgeRegistry.Snapshot local) {
        return remote.dummied.isEmpty()
                && local.dummied.isEmpty()
                && remote.ids.equals(local.ids)
                && remote.aliases.equals(local.aliases)
                && remote.blocked.equals(local.blocked)
                && remote.overrides.equals(local.overrides);
    }

}
