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

import java.util.Collections;
import java.util.Comparator;
import java.util.Set;

/**
 * One source of entries under one basin, such as a mod, a pack or a contribution in code.
 *
 * @param name     the first mod id, {@code strata/<pack>} or {@code world/<pack>}
 * @param modIds   every mod id a mod's source provides, empty for anything else
 * @param source   its files, null for {@link Band#CODE}, {@link Band#EDITS} and {@link Band#SYNCED}
 * @param legacy   whether it is read at its 1.12 locations instead of the new layout
 * @param adapted  whether the client reads it through {@code LegacyV2Adapter}, which asks for {@code lang/xx_YY.lang}
 *                 when the game wants {@code lang/xx_yy.lang}
 * @param after    the mod ids a mod loads after, by its own rules and by other mods' {@code before}
 * @param position its place in its band, lowest first
 */
public record Stratum(Band band,
        String name,
        Set<String> modIds,
        @Nullable StratumIndex source,
        boolean legacy,
        boolean adapted,
        Set<String> after,
        int position) implements Named {

    /**
     * Later strata in this order override earlier ones. Equal ones keep the order their provider listed them in.
     */
    public static final Comparator<Stratum> LAYER_ORDER = Comparator.comparing(Stratum::band)
            .thenComparingInt(Stratum::position);
    /**
     * The source of entries a client received, which arrive without their own.
     */
    public static final Stratum SYNCED = new Stratum(Band.SYNCED, "server sync", Set.of(), null, false, false, Set.of(),
            0);

    /**
     * Positions {@code order.json} assigns start here, above every pack index.
     */
    private static final int LISTED_BASE = 2_000_000;

    public Stratum {
        modIds = Set.copyOf(modIds);
        after = Set.copyOf(after);
    }

    /**
     * Contributed entries, below every file, or above every mod as {@link Band#EDITS}.
     */
    public static Stratum code(String modId, boolean edits) {
        return new Stratum(edits ? Band.EDITS : Band.CODE, modId + (edits ? " (edits)" : " (code)"), Set.of(), null,
                false, false, Set.of(), 0);
    }

    /**
     * The game jar, or its classpath root in a dev run.
     */
    public static Stratum vanilla(StratumIndex source) {
        return new Stratum(Band.VANILLA, "minecraft", Set.of(), source, true, false, Set.of(), 0);
    }

    /**
     * @param legacy whether it is neither a stratum nor a Cleanroom mod
     */
    public static Stratum mod(String modId, Set<String> modIds, StratumIndex source, boolean legacy,
            Set<String> after) {
        return new Stratum(Band.MODS, modId, modIds, source, legacy, false, after, 0);
    }

    /**
     * @param dir    its file name
     * @param legacy whether it is an old resource pack, which ships {@code pack.mcmeta} and neither
     *               {@code stratum.json} nor {@code data/}
     */
    public static Stratum pack(Band band, String dir, StratumIndex source, boolean legacy, int position) {
        String name = switch (band) {
            case RESOURCE_PACKS -> dir;
            case STRATA_PACKS -> "strata/" + dir;
            case WORLD_OVERRIDES -> "world/" + dir;
            default -> throw new IllegalArgumentException("A pack lives in a packs band, not " + band);
        };
        return new Stratum(band, name, Set.of(), source, legacy, false, Set.of(), position);
    }

    /**
     * Whether an override is what somebody asked for.
     * Between two unlisted mods, it is only when one names the other in its load order.
     */
    public static boolean deliberate(Stratum winner, Stratum loser) {
        return !(winner.isMod()
                && loser.isMod()
                && winner.position < LISTED_BASE
                && loser.position < LISTED_BASE
                && Collections.disjoint(winner.after, loser.modIds));
    }

    public boolean isMod() {
        return band == Band.MODS;
    }

    /**
     * Whether it is a pack under {@code <gamedir>/strata/} or {@code <world>/strata/}, or a resource pack.
     */
    public boolean isPack() {
        return band == Band.RESOURCE_PACKS || band == Band.STRATA_PACKS || band == Band.WORLD_OVERRIDES;
    }

    Stratum listed(int index) {
        return new Stratum(band, name, modIds, source, legacy, adapted, after, LISTED_BASE + index);
    }

    Stratum adapted(boolean adapted) {
        return new Stratum(band, name, modIds, source, legacy, adapted, after, position);
    }

    /**
     * Lowest first.
     */
    public enum Band {

        CODE,
        VANILLA,
        MODS,
        /**
         * Code's edits to what files define. Mods can't undo them, and packs still can.
         */
        EDITS,
        /**
         * The client's resource pack list. Legacy, since strata packs carry assets too.
         */
        RESOURCE_PACKS,
        STRATA_PACKS,
        WORLD_OVERRIDES,
        SYNCED

    }

}
