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

import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.Merged;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.relauncher.Side;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Vanilla structure templates as a server DATA category.
 */
public final class VanillaStructures {

    public static final Vein<byte[], Overrides<byte[]>> STRUCTURES = Vein
            .server("structures", Decoder.bytes(".nbt", VanillaStructures::checked))
            .merge(VanillaStructures::merge)
            .empty(Overrides.empty())
            .legacyAssets()
            .build();

    private VanillaStructures() { }

    /**
     * The template's bytes for {@code TemplateManager}, or null when nothing defines it.
     */
    public static @Nullable InputStream open(Namespaced id) {
        if (STRUCTURES.applied() == null) {
            return MinecraftServer.class.getResourceAsStream('/' + Discovery.legacyPath(id.namespace(), "structures")
                            + id.path() + ".nbt");
        }
        Merged<byte[]> structure = STRUCTURES.live(Side.SERVER).get(id);
        return structure == null ? null : new ByteArrayInputStream(structure.value());
    }

    private static Overrides<byte[]> merge(List<Deposit<byte[]>> entries) {
        List<Deposit<byte[]>> valid = new ArrayList<>(entries.size());
        for (Deposit<byte[]> entry : entries) {
            if (entry.value() != null && entry.source().source() == null) {
                try {
                    checked(entry.value());
                } catch (IOException | RuntimeException e) {
                    Reported.warn(CleanroomLog.strata(),
                            "[structures] Skipping '" + entry.id() + "' from '" + entry.source().name() + "': "
                                    + e.getMessage());
                    continue;
                }
            }
            valid.add(entry);
        }
        return StrataMerge.overriding("structures", valid);
    }

    private static byte[] checked(byte[] bytes) throws IOException {
        if (!Decoder.gzipped(bytes)) {
            throw new IOException("Not gzipped, which TemplateManager requires");
        }
        Decoder.readNbt(bytes);
        return bytes;
    }

}
