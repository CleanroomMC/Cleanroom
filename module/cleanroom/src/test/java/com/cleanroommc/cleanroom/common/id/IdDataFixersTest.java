/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.id;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.entity.item.EntityMinecartEmpty;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.entity.projectile.EntitySnowball;
import net.minecraft.entity.projectile.EntityTippedArrow;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.datafix.FixTypes;
import net.minecraftforge.common.util.CompoundDataFixer;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.common.registry.MinecraftTestHarness;

import static org.assertj.core.api.Assertions.assertThat;

/** Old numeric ids are converted in vanilla's own data only; mods use the same tag names for other things. */
@ForgeTestRunner.Isolated
public class IdDataFixersTest {

    @BeforeAll
    public static void setup() {
        MinecraftTestHarness.bootstrap();
    }

    /* Every tag name the converter knows, with values that mean nothing to it. */
    private static NBTTagCompound modData() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("id", "somemod:machine");
        tag.setInteger("Item", 264);
        tag.setInteger("Record", 2256);
        tag.setInteger("Primary", 7);
        tag.setInteger("Secondary", 7);
        tag.setInteger("blockId", 99999);
        tag.setString("Block", "northWall");
        for (String key : new String[] { "Tile", "TileID", "carried", "DisplayTile", "inTile" }) {
            tag.setInteger(key, 7);
        }
        return tag;
    }

    private static NBTTagCompound read(Entity entity, String key, int id) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger(key, id);
        IdDataFixers.beforeEntityRead(entity, tag);
        return tag;
    }

    @Test
    public void otherModsDataIsLeftAlone() {
        NBTTagCompound tag = modData();
        IdDataFixers.beforeTileEntityRead(new TileEntity() { }, tag);
        IdDataFixers.beforeEntityRead(
            new Entity(null) {

                @Override
                protected void entityInit() { }

                @Override
                protected void readEntityFromNBT(NBTTagCompound compound) { }

                @Override
                protected void writeEntityToNBT(NBTTagCompound compound) { }

            },
            tag
        );
        assertThat(tag).isEqualTo(modData());
    }

    @Test
    public void theWorldUpgradeLeavesOtherModsDataAlone() {
        CompoundDataFixer fixer = new CompoundDataFixer(new net.minecraft.util.datafix.DataFixer(1343));
        assertThat(fixer.process(FixTypes.BLOCK_ENTITY, modData())).isEqualTo(modData());
        assertThat(fixer.process(FixTypes.ENTITY, modData())).isEqualTo(modData());
    }

    @Test
    public void vanillaEntitiesAreStillConverted() {
        int glass = Block.getIdFromBlock(Blocks.GLASS);
        String name = "minecraft:glass";
        assertThat(read(new EntityFallingBlock(null), "TileID", glass).getString("Block")).isEqualTo(name);
        assertThat(read(new EntityFallingBlock(null), "Tile", glass).getString("Block")).isEqualTo(name);
        assertThat(read(new EntityFallingBlock(null), "TileID", 99999).getString("Block")).isNotEmpty();
        assertThat(read(new EntityEnderman(null), "carried", glass).getString("carried")).isEqualTo(name);
        assertThat(read(new EntityMinecartEmpty(null), "DisplayTile", glass).getString("DisplayTile")).isEqualTo(name);
        assertThat(read(new EntityTippedArrow(null), "inTile", glass).getString("inTile")).isEqualTo(name);
        assertThat(read(new EntitySnowball(null), "inTile", glass).getString("inTile")).isEqualTo(name);
        NBTTagCompound gone = new NBTTagCompound();
        gone.setString("Block", "gone_mod:block");
        IdDataFixers.beforeEntityRead(new EntityFallingBlock(null), gone);
        assertThat(gone.getString("Block")).isEqualTo("minecraft:sand");
    }

}
