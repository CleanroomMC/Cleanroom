/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.strata.source.AssetPacks;
import com.cleanroommc.cleanroom.strata.source.StratumProvider;
import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.cleanroom.util.Keyed;

import net.minecraftforge.fml.relauncher.Side;

/**
 * A top-level tree such as {@code data/}, and where its layers come from.
 * <p>
 * A server basin loads when a server starts and on {@code /reload}. A client basin loads when the game finishes loading
 * and with every resource reload.
 */
public record Basin(String id, String directory, Side side, StratumProvider provider) implements Keyed {

    /**
     * Server data from vanilla, mods, strata packs and per-world overrides, ordered by {@code order.json}.
     */
    public static final Basin DATA = new Basin("data", "data", Side.SERVER, StratumProviders.DATA);
    /**
     * Client assets from the vanilla jar and the client's resource pack list, mods and strata packs included, in
     * the user's pack order.
     */
    public static final Basin ASSETS = new Basin("assets", "assets", Side.CLIENT, AssetPacks.ASSETS);

    public Basin {
        if (!StrataRegistry.segment(id)) {
            throw new IllegalArgumentException("Invalid Strata basin id '" + id + "'");
        }
        for (String segment : directory.split("/", -1)) {
            if (!StrataRegistry.segment(segment)) {
                throw new IllegalArgumentException("Invalid Strata basin directory '" + directory + "'");
            }
        }
    }

    @Override
    public String toString() {
        return id;
    }

}
