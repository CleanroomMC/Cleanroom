/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.registry;

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;

import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Bootstrap;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ContainerType;
import net.minecraftforge.fml.common.discovery.ModCandidate;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder;
import net.minecraftforge.registries.GameData;
import net.minecraftforge.registries.ObjectHolderRegistry;
import net.minecraftforge.registries.RegistryManager;

import java.io.File;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// Registers a block and freezes the registries
@ForgeTestRunner.Isolated
public class RegistryHooksTest {

    @Test
    void openingAMatchingWorldFillsTheHoldersOfLateEntries() {
        System.setProperty("fml.queryResult", "confirm");
        Bootstrap.register();
        new ForgeLifecycle(null, _ -> { });
        File jar = new File("tweaks.jar");
        ASMDataTable table = new ASMDataTable();
        table.addASMData(new ModCandidate(jar, jar, ContainerType.JAR), ObjectHolder.class.getName(),
                Holder.class.getName(), "LATE", Map.of("value", "tweaks:late"));
        ObjectHolderRegistry.INSTANCE.findObjectHolders(table);
        ObjectHolderRegistry.INSTANCE.applyObjectHolders();
        Block late = new Block(Material.ROCK).setRegistryName("tweaks", "late");
        ForgeRegistries.BLOCKS.register(late);
        GameData.freezeData();
        assertThat(Holder.LATE).isNull();

        GameData.injectSnapshot(RegistryManager.ACTIVE.takeSnapshot(true), true, true);

        assertThat(Holder.LATE).isSameAs(late);
    }

    public static class Holder {

        @ObjectHolder("tweaks:late") public static final Block LATE = null;

    }

}
