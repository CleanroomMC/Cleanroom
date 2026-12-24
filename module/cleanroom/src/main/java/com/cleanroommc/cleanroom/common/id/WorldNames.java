/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.id;

import org.jspecify.annotations.Nullable;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;
import net.minecraftforge.registries.RegistryManager;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Every registry name the open world has been saved with, kept in level.dat ({@code FML}/{@code Names}). A name that is
 * gone on the next load is offered to mods through {@code RegistryEvent.MissingMappings}, so content a mod renamed
 * keeps working. Names are never dropped: chunks not saved since a rename still hold the old one.
 * <p>
 * Apart from {@link LegacyIds}, whose table must stay exactly as the old world had it.
 */
public final class WorldNames {

    public static final String KEY = "Names";
    private static final String NAMES = "names";
    private static final String ALIASES = "aliases";

    /* Names by registry as of the last load; not changed after it is set. */
    private static volatile Map<ResourceLocation, Set<ResourceLocation>> known = Map.of();

    private WorldNames() { }

    /** Adds the saved names to {@code snapshot}, which holds an old world's id table or nothing. */
    public static void read(NBTTagCompound saved, Map<ResourceLocation, ForgeRegistry.Snapshot> snapshot) {
        for (String key : saved.getKeySet()) {
            NBTTagCompound registry = saved.getCompoundTag(key);
            ForgeRegistry.Snapshot into = snapshot.computeIfAbsent(
                new ResourceLocation(key), name -> new ForgeRegistry.Snapshot()
            );
            NBTTagList names = registry.getTagList(NAMES, 8);
            for (int i = 0; i < names.tagCount(); i++) {
                into.ids.putIfAbsent(new ResourceLocation(names.getStringTagAt(i)), -1);
            }
            NBTTagCompound aliases = registry.getCompoundTag(ALIASES);
            for (String from : aliases.getKeySet()) {
                into.aliases.put(new ResourceLocation(from), new ResourceLocation(aliases.getString(from)));
            }
        }
        Map<ResourceLocation, Set<ResourceLocation>> loaded = new HashMap<>();
        snapshot.forEach((registry, names) -> loaded.put(registry, Set.copyOf(names.ids.keySet())));
        known = loaded;
    }

    public static NBTTagCompound write() {
        Map<ResourceLocation, Set<ResourceLocation>> all = new HashMap<>();
        known.forEach((registry, names) -> all.put(registry, new HashSet<>(names)));
        RegistryManager.ACTIVE
            .takeSnapshot(true)
            .forEach((registry, now) -> all.computeIfAbsent(registry, name -> new HashSet<>())
                .addAll(now.ids.keySet()));
        NBTTagCompound saved = new NBTTagCompound();
        all.forEach((name, names) -> {
            ForgeRegistry<?> registry = RegistryManager.ACTIVE.getRegistry(name);
            saved.setTag(name.toString(), write(registry, names));
        });
        return saved;
    }

    public static void clear() {
        known = Map.of();
    }

    private static <V extends IForgeRegistryEntry<V>> NBTTagCompound write(
        @Nullable ForgeRegistry<V> registry, Set<ResourceLocation> names) {
        NBTTagList list = new NBTTagList();
        NBTTagCompound aliases = new NBTTagCompound();
        names.stream().sorted(Comparator.comparing(ResourceLocation::toString)).forEach(name -> {
            list.appendTag(new NBTTagString(name.toString()));
            // Resolves without being registered: a mod mapped the old name to a new one
            if (registry != null && !registry.getKeys().contains(name) && registry.containsKey(name)) {
                aliases.setString(name.toString(), registry.getKey(registry.getValue(name)).toString());
            }
        });
        NBTTagCompound saved = new NBTTagCompound();
        saved.setTag(NAMES, list);
        saved.setTag(ALIASES, aliases);
        return saved;
    }

}
