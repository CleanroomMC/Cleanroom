/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraftforge.registries;

import com.cleanroommc.cleanroom.common.id.LegacyIds;
import com.cleanroommc.cleanroom.common.id.WorldNames;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.FMLContainer;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.MinecraftTestHarness;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** A world remembers the names it was saved with, so a mod that renames a block can still map the old one. */
@ForgeTestRunner.Isolated
public class WorldNamesTest {

    @BeforeAll
    public static void setup() {
        MinecraftTestHarness.bootstrap();
        GameData.freezeData();
    }

    @AfterEach
    public void close() {
        WorldNames.clear();
        LegacyIds.clear();
    }

    /* What the FML container saves for the open world, as if {@code old} had been registered then. */
    private static NBTTagCompound savedWith(String old) {
        NBTTagCompound fml = new FMLContainer().getDataForWriting(null, null);
        NBTTagCompound blocks = fml.getCompoundTag(WorldNames.KEY).getCompoundTag("minecraft:blocks");
        blocks.getTagList("names", 8).appendTag(new NBTTagString(old));
        return fml;
    }

    private static Set<String> names(NBTTagCompound saved) {
        NBTTagList list = saved.getCompoundTag("minecraft:blocks").getTagList("names", 8);
        Set<String> names = new HashSet<>();
        for (int i = 0; i < list.tagCount(); i++) {
            names.add(list.getStringTagAt(i));
        }
        return names;
    }

    private static Set<ResourceLocation> load(NBTTagCompound fml, Map<ResourceLocation, Block> renames) {
        Set<ResourceLocation> asked = new HashSet<>();
        Object listener = RegistryCleanupTest.missingListener(mapping -> {
            asked.add(mapping.key);
            if (renames.containsKey(mapping.key)) {
                mapping.remap(renames.get(mapping.key));
            }
        });
        MinecraftForge.EVENT_BUS.register(listener);
        try {
            new FMLContainer().readData(null, null, Map.of(), fml);
        } finally {
            MinecraftForge.EVENT_BUS.unregister(listener);
        }
        return asked;
    }

    @Test
    public void renamedBlockIsMappedInAWorldWithoutAnIdTable() {
        ResourceLocation old = new ResourceLocation("names_test", "old_name");
        assertThat(load(savedWith(old.toString()), Map.of(old, Blocks.STONE))).containsExactly(old);
        assertThat(Block.REGISTRY.getObject(old)).isSameAs(Blocks.STONE);
        // Chunks not visited since still hold the old name, so it is saved again with what it became
        NBTTagCompound again = WorldNames.write();
        assertThat(names(again)).contains(old.toString(), "minecraft:stone");
        assertThat(again.getCompoundTag("minecraft:blocks").getCompoundTag("aliases").getString(old.toString())).isEqualTo(
            "minecraft:stone"
        );
        // Another world knows nothing of it
        WorldNames.clear();
        assertThat(names(WorldNames.write())).doesNotContain(old.toString()).contains("minecraft:stone");
    }

    @Test
    public void savedMappingWorksWithoutTheMod() {
        ResourceLocation old = new ResourceLocation("names_test", "mapped_before");
        NBTTagCompound fml = savedWith(old.toString());
        fml.getCompoundTag(WorldNames.KEY).getCompoundTag("minecraft:blocks").getCompoundTag("aliases").setString(
            old.toString(), "minecraft:glass"
        );
        assertThat(load(fml, Map.of())).isEmpty();
        assertThat(Block.REGISTRY.getObject(old)).isSameAs(Blocks.GLASS);
    }

    @Test
    public void unmappedNamesAreKeptForLater() {
        ResourceLocation gone = new ResourceLocation("names_test", "gone");
        assertThat(load(savedWith(gone.toString()), Map.of())).containsExactly(gone);
        assertThat(names(WorldNames.write())).contains(gone.toString());
    }

    @Test
    public void anOldWorldsIdTableStaysAsItWas() {
        ResourceLocation old = new ResourceLocation("names_test", "from_table");
        ForgeRegistry.Snapshot blocks = new ForgeRegistry.Snapshot();
        blocks.ids.put(old, 900);
        NBTTagCompound table = new NBTTagCompound();
        table.setTag("minecraft:blocks", blocks.write());
        NBTTagCompound fml = new NBTTagCompound();
        fml.setTag("Registries", table.copy());
        assertThat(load(fml, new HashMap<>(Map.of(old, Blocks.DIRT)))).containsExactly(old);
        assertThat(LegacyIds.registriesForWriting()).isEqualTo(table);
        assertThat(LegacyIds.block(900)).isSameAs(Blocks.DIRT);
        assertThat(names(WorldNames.write())).contains(old.toString());
    }

}
