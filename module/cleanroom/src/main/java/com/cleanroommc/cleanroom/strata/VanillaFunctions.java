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
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.util.Namespaced;

import net.minecraft.advancements.FunctionManager;
import net.minecraft.command.FunctionObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Vanilla functions as a server DATA category.
 */
public final class VanillaFunctions {

    public static final Vein<List<String>, Map<Namespaced, List<Deposit<List<String>>>>> FUNCTIONS = Vein
            .server("functions", Decoder.text(".mcfunction", lines -> lines))
            .candidates()
            .legacyWorld()
            .check((prepared, problems) -> {
                MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
                if (server == null) {
                    problems.add("no server is running, so no command manager to parse commands against");
                } else {
                    FunctionManager manager = server.getFunctionManager();
                    StrataMerge.overriding("functions", prepared, entry -> FunctionObject.create(manager,
                                    entry.value()),
                            problems);
                }
                return null;
            })
            .build();

    private VanillaFunctions() { }

    /**
     * Fills {@code functions} for {@code manager}.
     *
     * @return false before Strata loaded any, so the manager reads them itself
     */
    public static boolean load(FunctionManager manager, Map<ResourceLocation, FunctionObject> functions) {
        if (FUNCTIONS.applied() == null) {
            return false;
        }
        StrataMerge.overriding("functions", FUNCTIONS.live(Side.SERVER), entry -> FunctionObject.create(manager,
                        entry.value()),
                new ArrayList<>())
                .byId()
                .forEach((id, function) -> functions.put(Deposit.location(id), function.value()));
        return true;
    }

}
