/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ManifestKeys;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * A candidate for legacy coremod loading.
 *
 * @param plugin     the {@code FMLCorePlugin} to construct, or null
 * @param tweaker    the {@code TweakClass} to cascade, or null
 * @param tweakOrder the tweaker's {@code TweakOrder}
 * @param skipped    whether the legacy module reads nothing from the source, which holds for directories, the jars a
 *                   {@code NonModDeps} mod nests and the sources the declared list skips
 */
record CoremodCandidate(@Nullable String plugin, @Nullable String tweaker, int tweakOrder, boolean skipped) {

    private static final CoremodCandidate NONE = new CoremodCandidate(null, null, 0, false);
    private static final CoremodCandidate SKIPPED = new CoremodCandidate(null, null, 0, true);

    /**
     * Decides every source once.
     *
     * @param skipped sources the declared list skips, whose plugin and tweaker never run
     */
    static Obj2ObjMap<Source, CoremodCandidate> decide(List<SourceScan> sources, Predicate<Source> skipped) {
        Set<Source> nonModParents = sources.stream()
                .filter(scan -> Boolean.parseBoolean(scan.manifest().get(ManifestKeys.NON_MOD_DEPS)))
                .map(SourceScan::source)
                .collect(Collectors.toSet());
        Obj2ObjMap.Builder<Source, CoremodCandidate> candidates = Obj2ObjMap.builder();
        for (SourceScan scan : sources) {
            candidates.put(scan.source(),
                    Files.isDirectory(scan.source().path())
                            || nonModParents.contains(scan.source().parent())
                            || skipped.test(scan.source())
                            ? SKIPPED
                            : of(scan));
        }
        return candidates.build();
    }

    /**
     * Only Forge mods declare plugins and tweakers, Cleanroom mods that do the same are reported and ignored.
     */
    static CoremodCandidate of(SourceScan scan) {
        Obj2ObjMap<String, String> manifest = scan.manifest();
        String plugin = manifest.get(ManifestKeys.CORE_PLUGIN);
        String tweaker = manifest.get(ManifestKeys.TWEAK_CLASS);
        boolean forge = scan.modTypes().contains(ManifestKeys.FORGE_MOD_TYPE);
        if (plugin == null && tweaker == null) {
            return NONE;
        }
        if (scan.facet(Facets.MOD) != null || scan.cleanroomMod() && !forge) {
            CleanroomLog.bedrock()
                    .warn("Ignoring the FMLCorePlugin {} and TweakClass {} of {}, because only Forge mods declare them",
                            plugin, tweaker, scan.source());
            return NONE;
        }
        if (tweaker != null) {
            if (ManifestKeys.FILE_DIRECTOR_TWEAKER.equals(tweaker)) {
                // Bedrock ran the first copy from the mods, and running any copy here would be too late for what it installs
                return NONE;
            }
            boolean mixin = ManifestKeys.MIXIN_TWEAKER.equals(tweaker);
            return new CoremodCandidate(mixin ? plugin : null, tweaker, order(manifest.get("TweakOrder")), false);
        }
        if (!forge) {
            CleanroomLog.bedrock()
                    .warn("Skipping the loading plugin {} of {}, whose ModType {} doesn't name {}", plugin,
                            scan.source(), scan.modTypes(), ManifestKeys.FORGE_MOD_TYPE);
            return NONE;
        }
        return new CoremodCandidate(plugin, null, 0, false);
    }

    private static int order(@Nullable String value) {
        try {
            return value == null ? 0 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

}
