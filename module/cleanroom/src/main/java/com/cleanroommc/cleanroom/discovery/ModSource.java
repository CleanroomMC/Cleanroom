/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.discovery;

import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.mod.ModLoading;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ModCandidate;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A file or directory that may hold mods, with the mods found in it. Old mods see it as a {@link ModCandidate}, which
 * is only built when one asks.
 */
public final class ModSource {

    /**
     * Set once a mod uses {@code ModContainerFactory}, which may then hold container types besides {@code @Mod}'s.
     */
    public static volatile boolean customContainers;

    private final File file;
    private final File resources;
    private final Set<String> classes = new HashSet<>();
    private final List<String> packages = new ArrayList<>();

    private @Nullable SourceScan scan;
    private @Nullable ModCandidate candidate;
    private List<ModContainer> mods = List.of();
    private boolean listed;

    /**
     * @param resources the directory holding the resources, or the file itself
     */
    public ModSource(File file, File resources) {
        this.file = file;
        this.resources = resources;
    }

    /**
     * A source an old mod made itself.
     */
    public ModSource(File file, File resources, ModCandidate candidate) {
        this.file = file;
        this.resources = resources;
        this.candidate = candidate;
    }

    public File file() {
        return file;
    }

    public File resources() {
        return resources;
    }

    /**
     * @return null when Bedrock didn't index the file
     */
    public @Nullable SourceScan scan() {
        return scan;
    }

    public List<ModContainer> mods() {
        return mods;
    }

    public void mods(List<ModContainer> found) {
        mods = found;
    }

    /**
     * Builds the containers of the scan's mods, and lets {@code table} answer for its classes.
     */
    public List<ModContainer> explore(SourceScan scan, ASMDataTable table) {
        this.scan = scan;
        if (table instanceof IndexedDataTable indexed) {
            indexed.index(this);
        } else {
            // A table an old mod made itself
            ForgeAnnotations.all(this, data -> table.addASMData(candidate(), data.getAnnotationName(),
                            data.getClassName(), data.getObjectName(), data.getAnnotationInfo()));
            packages().forEach(pkg -> table.registerPackage(candidate(), pkg));
        }
        mods = ModLoading.containers(this, scan);
        mods.forEach(table::addContainer);
        return mods;
    }

    public synchronized ModCandidate candidate() {
        if (candidate == null) {
            candidate = new ModCandidate(this);
        }
        return candidate;
    }

    /**
     * Whether the scan holds a class directly in the package.
     */
    public boolean holds(String pkg) {
        if (scan == null) {
            return false;
        }
        String prefix = pkg.replace('.', '/') + '/';
        return scan.classes()
                .under(prefix)
                .stream()
                .anyMatch(name -> name.indexOf('/', prefix.length()) < 0 && ForgeAnnotations.recorded(name));
    }

    /**
     * Internal names.
     */
    public Set<String> classes() {
        list();
        return classes;
    }

    public List<String> packages() {
        list();
        return packages;
    }

    /**
     * @param name an internal name
     * @return the class's package, or null for the default package
     */
    public @Nullable String add(String name) {
        classes.add(name);
        int end = name.lastIndexOf('/');
        if (end < 0) {
            return null;
        }
        String pkg = name.substring(0, end).replace('/', '.');
        if (packages.isEmpty() || !packages.getLast().equals(pkg)) {
            packages.add(pkg);
        }
        return pkg;
    }

    private synchronized void list() {
        if (scan == null || listed) {
            return;
        }
        listed = true;
        for (String name : scan.classes()) {
            if (ForgeAnnotations.recorded(name)) {
                add(name);
            }
        }
    }

}
