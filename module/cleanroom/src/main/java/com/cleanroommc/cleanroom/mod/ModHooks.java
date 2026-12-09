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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.apache.maven.artifact.versioning.ComparableVersion;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.fml.common.LoaderException;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.StartupQuery;
import net.minecraftforge.fml.common.ZipperUtil;
import net.minecraftforge.fml.common.versioning.ArtifactVersion;
import net.minecraftforge.fml.common.versioning.DefaultArtifactVersion;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * What Forge's loader asks of Cleanroom mods.
 */
public final class ModHooks {

    private ModHooks() { }

    /**
     * Adds every {@code provides} id under its mod's version, so a dependency on it is met, then stops the launch when a
     * mod's {@code conflicts} holds.
     *
     * @param versions every loaded mod's version by id, which Forge checks requirements against
     */
    public static void checkConflicts(List<ModContainer> mods, Obj2ObjMap<String, ArtifactVersion> versions) {
        Obj2ObjMap<String, ModContainer> standIns = Obj2ObjMap.create();
        for (ModContainer mod : mods) {
            for (String provided : provides(mod)) {
                if (versions.putIfAbsent(provided, new DefaultArtifactVersion(provided, mod.getVersion())) == null) {
                    standIns.put(provided, mod);
                }
            }
        }
        List<String> conflicts = new ArrayList<>();
        for (ModContainer mod : mods) {
            if (mod instanceof CleanroomModContainer container) {
                conflicts.addAll(container.conflicts(versions, standIns));
            }
        }
        if (!conflicts.isEmpty()) {
            throw new LoaderException("Mods that conflict are installed together. Remove one of each pair:\n"
                            + String.join("\n", conflicts));
        }
    }

    /**
     * The id of the container that answers to the id, so an id a Cleanroom mod {@code provides} maps to that mod.
     */
    public static String canonicalId(String id) {
        ModContainer mod = ModLoading.container(id);
        return mod == null ? id : mod.getModId();
    }

    /**
     * Asks before a world loads that was last saved with a version of a mod older than its {@code compatibleSince.saves},
     * or newer than the version installed. One prompt lists every such mod, and a backup is made on confirm.
     *
     * @param tag Forge's world data, whose {@code ModList} holds each mod's version at the last save
     */
    public static void checkSaves(NBTTagCompound tag) {
        NBTTagList saved = tag.getTagList("ModList", 10);
        List<String> breaks = new ArrayList<>();
        for (int i = 0; i < saved.tagCount(); i++) {
            String id = saved.getCompoundTagAt(i).getString("ModId");
            String version = saved.getCompoundTagAt(i).getString("ModVersion");
            if (!(ModLoading.container(id) instanceof CleanroomModContainer container)) {
                continue;
            }
            ModDescriptor mod = container.descriptor();
            ComparableVersion then = new ComparableVersion(version);
            if (mod.compatibility().savesSince() != null
                    && then.compareTo(new ComparableVersion(mod.compatibility().savesSince())) < 0) {
                breaks.add(mod.name() + " " + mod.version() + " no longer supports worlds saved before version "
                                + mod.compatibility().savesSince() + ". This world was saved with " + version);
            } else if (then.compareTo(new ComparableVersion(mod.version())) > 0) {
                breaks.add(mod.name() + " " + mod.version() + " is older than version " + version
                                + ", which this world was saved with");
            }
        }
        if (breaks.isEmpty()) {
            return;
        }
        String text = "This world may not load correctly with the mods installed.\n\n" + String.join("\n", breaks)
                + "\n\nA backup is made before the world loads. Load it anyway?";
        if (!StartupQuery.confirm(text)) {
            StartupQuery.abort();
        }
        if (Boolean.getBoolean("fml.doNotBackup")) {
            CleanroomLog.mods().error("Loading the world without a backup, because fml.doNotBackup is set");
            return;
        }
        try {
            ZipperUtil.backupWorld();
        } catch (IOException e) {
            StartupQuery.notify("The world backup couldn't be created.\n\n" + e);
            StartupQuery.abort();
        }
    }

    /**
     * The ids the mod also answers to.
     */
    static List<String> provides(ModContainer mod) {
        if (mod instanceof CleanroomModContainer container) {
            return container.descriptor().relations().provides();
        }
        return mod.getModId().equals(ScalaRuntimes.MOD_ID) ? List.of(ScalaRuntimes.SCALAR_ID) : List.of();
    }

}
