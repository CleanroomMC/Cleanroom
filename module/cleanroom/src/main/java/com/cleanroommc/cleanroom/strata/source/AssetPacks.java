/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;
import java.util.Set;
import java.util.function.Function;

/**
 * The ASSETS root's provider, and the client's pack list it reads.
 */
public final class AssetPacks {

    private static final Object LOCK = new Object();

    private static List<AssetPack> packs = List.of();
    private static @Nullable StratumIndex assetIndex;

    /**
     * The game jar, the launcher's asset index above it, then one stratum per pack Strata can list in the client's last
     * resource reload. A mod's pack joins the mods band, a pack in {@code <gamedir>/strata/} the strata packs band,
     * and every other pack the legacy resource packs band in the user's order.
     */
    public static final StratumProvider ASSETS = () -> {
        Path dir = StratumProviders.strataPacksDir();
        Function<Set<String>, Set<String>> after = StratumProviders.loadsAfter();
        return () -> {
            List<Stratum> strata = new ArrayList<>();
            try {
                strata.addAll(StratumProviders.vanilla());
                Path vanilla = strata.isEmpty() ? null : canonical(strata.getFirst().source());
                Map<Path, String> strataPacks = new HashMap<>();
                for (Path pack : StratumProviders.strataPacks(dir)) {
                    strataPacks.put(StratumProviders.canonical(pack.toFile()), pack.getFileName().toString());
                }
                // Read here rather than in the capture, which a resource reload may outdate by closing its packs
                synchronized (LOCK) {
                    if (assetIndex != null) {
                        strata.add(Stratum.vanilla(assetIndex));
                    }
                    for (int i = 0; i < packs.size(); i++) {
                        AssetPack pack = packs.get(i);
                        Path path = canonical(pack.files());
                        if (path.equals(vanilla)) {
                            continue;
                        }
                        StratumIndex source = pack.files().borrow();
                        String strataName = strataPacks.get(path);
                        Stratum stratum;
                        if (!pack.modIds().isEmpty()) {
                            stratum = Stratum.mod(pack.modIds().getFirst(), pack.modIds(), source, false,
                                    after.apply(pack.modIds()));
                        } else if (strataName != null) {
                            stratum = Stratum.pack(Stratum.Band.STRATA_PACKS, strataName, source, false, i);
                        } else {
                            stratum = Stratum.pack(Stratum.Band.RESOURCE_PACKS, pack.name(), source, false, i);
                        }
                        strata.add(stratum.adapted(pack.adapted()));
                    }
                }
            } catch (Throwable t) {
                new Strata(strata).close();
                throw t;
            }
            return strata;
        };
    };

    private AssetPacks() { }

    /**
     * Publishes the new pack list before the game's manager closes the previous packs.
     */
    public static void update(List<AssetPack> packs, @Nullable StratumIndex assetIndex) {
        synchronized (LOCK) {
            AssetPacks.packs = List.copyOf(packs);
            AssetPacks.assetIndex = assetIndex;
        }
    }

    private static Path canonical(StratumIndex files) {
        return StratumProviders.canonical(files.path().toFile());
    }

    /**
     * @param files   the resource manager's open files, which this root borrows
     * @param modIds  the mods a mod's pack holds in mod order, empty for a resource pack
     * @param adapted whether the pack sits behind {@code LegacyV2Adapter}
     */
    public record AssetPack(String name, StratumIndex files, SequencedSet<String> modIds, boolean adapted)
            implements Named { }

}
