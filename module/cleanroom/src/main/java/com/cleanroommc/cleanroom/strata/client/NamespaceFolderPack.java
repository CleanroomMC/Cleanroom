/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.resources.AbstractResourcePack;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.FolderResourcePack;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.client.resources.data.MetadataSerializer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A folder in the game directory that holds namespaces at its root, {@code <ns>/<path>} rather than
 * {@code assets/<ns>/<path>}. {@code resources} sits above the mods and below the resource packs, {@code oresources}
 * above every resource pack.
 */
public final class NamespaceFolderPack extends FolderResourcePack {

    private static final String ASSETS = "assets/";
    // They read these same folders, which these packs already serve
    private static final Set<String> REPLACED = Set.of("lumien.resourceloader.loader.NormalResourceLoader",
            "lumien.resourceloader.loader.OverridingResourceLoader");

    /**
     * {@code strata/} as the last resource reload listed it, and its stamp then
     */
    private static volatile @Nullable Path listedDir;
    private static volatile long listedStamp;

    private NamespaceFolderPack(File folder) {
        super(folder);
    }

    /**
     * Adds {@code resources} above the game's own packs, {@code oresources} above the resource packs, and the strata
     * packs on top, where they exist.
     *
     * @param defaults how many of {@code packs} are the game's own, which the resource packs follow
     */
    public static void addTo(List<IResourcePack> packs, int defaults, File gameDir) {
        File overriding = new File(gameDir, "oresources");
        if (overriding.isDirectory()) {
            packs.add(new NamespaceFolderPack(overriding));
        }
        File resources = new File(gameDir, "resources");
        if (resources.isDirectory()) {
            packs.add(defaults, new NamespaceFolderPack(resources));
        }
        // A strata pack needs no pack.mcmeta, which the language manager reads from every pack
        Path strata = gameDir.toPath().resolve(StratumProviders.PACKS_DIR);
        listedStamp = StratumProviders.stamp(strata);
        listedDir = strata;
        for (Path pack : StratumProviders.strataPacks(strata)) {
            packs.add(Files.isDirectory(pack)
                            ? new FolderResourcePack(pack.toFile()) {

                                @Override
                                public <T extends IMetadataSection> @Nullable T getPackMetadata(
                                        MetadataSerializer serializer, String section) throws IOException {
                                    return hasResourceName("pack.mcmeta")
                                            ? super.getPackMetadata(serializer, section)
                                            : null;
                                }

                            }
                            : new FileResourcePack(pack.toFile()) {

                                @Override
                                public <T extends IMetadataSection> @Nullable T getPackMetadata(
                                        MetadataSerializer serializer, String section) throws IOException {
                                    return hasResourceName("pack.mcmeta")
                                            ? super.getPackMetadata(serializer, section)
                                            : null;
                                }

                            });
        }
    }

    /**
     * Whether {@code strata/} changed on disk since the last resource reload listed its packs.
     */
    public static boolean strataChanged() {
        Path dir = listedDir;
        return dir != null && StratumProviders.stamp(dir) != listedStamp;
    }

    /**
     * Whether {@code pack} reads a folder these packs serve, such as ResourceLoader's packs, or another pack on the same
     * folder.
     */
    static boolean replaces(IResourcePack pack, ObjSet<Path> folders) {
        return !(pack instanceof NamespaceFolderPack)
                && (REPLACED.contains(pack.getClass().getName())
                        || pack instanceof AbstractResourcePack other
                                && other.getResourcePackFile() != null
                                && folders.contains(StratumProviders.canonical(other.getResourcePackFile())));
    }

    private static String local(String name) {
        return name.startsWith(ASSETS) ? name.substring(ASSETS.length()) : name;
    }

    @Override
    public Set<String> getResourceDomains() {
        Set<String> domains = new HashSet<>();
        File[] folders = resourcePackFile.listFiles(File::isDirectory);
        if (folders != null) {
            for (File folder : folders) {
                String name = folder.getName();
                if (name.equals(name.toLowerCase(Locale.ROOT))) {
                    domains.add(name);
                } else {
                    logNameNotLowercase(name);
                }
            }
        }
        return domains;
    }

    @Override
    public <T extends IMetadataSection> @Nullable T getPackMetadata(MetadataSerializer serializer, String section)
            throws IOException {
        return hasResourceName("pack.mcmeta") ? super.getPackMetadata(serializer, section) : null;
    }

    @Override
    protected InputStream getInputStreamByName(String name) throws IOException {
        return super.getInputStreamByName(local(name));
    }

    @Override
    protected boolean hasResourceName(String name) {
        return super.hasResourceName(local(name));
    }

}
