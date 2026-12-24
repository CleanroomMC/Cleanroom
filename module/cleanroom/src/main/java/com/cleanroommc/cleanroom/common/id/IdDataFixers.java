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

import com.cleanroommc.common.CleanroomVersion;

import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.BlockJukebox;
import net.minecraft.block.state.IBlockState;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.entity.item.EntityMinecart;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.entity.monster.EntityZombieVillager;
import net.minecraft.entity.passive.EntityVillager;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.entity.projectile.EntityThrowable;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTUtil;
import net.minecraft.potion.Potion;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityBeacon;
import net.minecraft.tileentity.TileEntityFlowerPot;
import net.minecraft.tileentity.TileEntityPiston;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.datafix.FixTypes;
import net.minecraft.util.datafix.IFixableData;
import net.minecraftforge.common.util.CompoundDataFixer;
import net.minecraftforge.common.util.ModFixs;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.VillagerRegistry;

/**
 * Converts the numeric ids vanilla tile entities, entities and item stacks saved into registry names, in one place
 * instead of a patch per class. Tile entities and entities are converted as they are read, when their class is known.
 */
@SuppressWarnings("deprecation")
public final class IdDataFixers {

    public static final int VERSION = 1;

    private IdDataFixers() { }

    public static void register(CompoundDataFixer fixer) {
        ModFixs modFixs = fixer.init(CleanroomVersion.MOD_ID, VERSION);
        modFixs.registerFix(FixTypes.ITEM_INSTANCE, new IFixableData() {

            @Override
            public int getFixVersion() {
                return VERSION;
            }

            @Override
            public NBTTagCompound fixTagCompound(NBTTagCompound compound) {
                if (compound.hasKey("tag", 10)) {
                    normalizeStackTag(compound.getCompoundTag("tag"));
                }
                return compound;
            }

        });
    }

    public static void normalizeStackTag(@Nullable NBTTagCompound tag) {
        if (tag == null) {
            return;
        }
        normalizeEnchantmentList(tag, "ench");
        normalizeEnchantmentList(tag, "StoredEnchantments");
    }

    /* By class, not by tag: other mods use the same tag names for their own data. */
    public static void beforeTileEntityRead(TileEntity te, NBTTagCompound compound) {
        switch (te) {
            case TileEntityBeacon ignored -> {
                fixBeaconEffectTag(compound, "PrimaryName", "Primary");
                fixBeaconEffectTag(compound, "SecondaryName", "Secondary");
            }
            case TileEntityPiston ignored -> fixPistonTag(compound);
            case TileEntityFlowerPot ignored -> fixFlowerPotTag(compound);
            case BlockJukebox.TileEntityJukebox ignored -> fixJukeboxTag(compound);
            default -> { }
        }
    }

    public static void afterTileEntityWrite(TileEntity te, NBTTagCompound compound) {
        if (te instanceof TileEntityBeacon beacon) {
            int p = beacon.getField(1);
            int s = beacon.getField(2);
            LegacyIds.writePotionName(compound, "PrimaryName", p < 0 ? null : Potion.getPotionById(p));
            LegacyIds.writePotionName(compound, "SecondaryName", s < 0 ? null : Potion.getPotionById(s));
        } else if (te instanceof TileEntityPiston piston) {
            IBlockState state = piston.getPistonState();
            if (state != null) {
                compound.setTag("blockState", NBTUtil.writeBlockState(new NBTTagCompound(), state));
            }
        }
    }

    /* By class, like {@link #beforeTileEntityRead}. */
    public static void beforeEntityRead(Entity entity, NBTTagCompound compound) {
        switch (entity) {
            case EntityFallingBlock ignored -> fixFallingBlockTag(compound);
            case EntityEnderman ignored -> fixBlockTag(compound, "carried", 0xFFFF);
            case EntityMinecart ignored -> fixBlockTag(compound, "DisplayTile", -1);
            case EntityArrow ignored -> fixBlockTag(compound, "inTile", 0xFF);
            case EntityThrowable ignored -> fixBlockTag(compound, "inTile", 0xFF);
            case EntityVillager ignored -> fixProfessionTag(compound);
            case EntityZombieVillager ignored -> fixProfessionTag(compound);
            default -> { }
        }
    }

    public static void afterEntityRead(Entity entity, NBTTagCompound compound) {
        if (entity instanceof EntityEnderman enderman && compound.hasKey("carriedState", 10)) {
            enderman.setHeldBlockState(NBTUtil.readBlockState(compound.getCompoundTag("carriedState")));
        } else if (entity instanceof EntityMinecart minecart &&
            compound.getBoolean("CustomDisplayTile") &&
            compound.hasKey("DisplayState", 10)) {
            minecart.setDisplayTile(NBTUtil.readBlockState(compound.getCompoundTag("DisplayState")));
        }
    }

    public static void afterEntityWrite(Entity entity, NBTTagCompound compound) {
        if (entity instanceof EntityFallingBlock falling && falling.getBlock() != null) {
            compound.setTag("BlockState", NBTUtil.writeBlockState(new NBTTagCompound(), falling.getBlock()));
        } else if (entity instanceof EntityEnderman enderman && enderman.getHeldBlockState() != null) {
            compound.setTag(
                "carriedState", NBTUtil.writeBlockState(new NBTTagCompound(), enderman.getHeldBlockState())
            );
        } else if (entity instanceof EntityMinecart minecart && minecart.hasDisplayTile()) {
            compound.setTag("DisplayState", NBTUtil.writeBlockState(new NBTTagCompound(), minecart.getDisplayTile()));
        } else if (entity instanceof EntityVillager villager) {
            ResourceLocation rl = villager.getProfessionForge().getRegistryName();
            if (rl != null) {
                compound.setString("ProfessionName", rl.toString());
            }
        } else if (entity instanceof EntityZombieVillager zombieVillager) {
            ResourceLocation rl = zombieVillager.getForgeProfession().getRegistryName();
            if (rl != null) {
                compound.setString("ProfessionName", rl.toString());
            }
        } else if (entity instanceof EntityArrow && compound.hasKey("inTile", 8)) {
            Block b = Block.getBlockFromName(compound.getString("inTile"));
            if (b != null) {
                compound.setTag(
                    "inBlockState",
                    NBTUtil.writeBlockState(new NBTTagCompound(), b.getStateFromMeta(compound.getByte("inData") & 0xFF))
                );
            }
        }
    }

    private static void fixJukeboxTag(NBTTagCompound compound) {
        if (compound.hasKey("RecordItem", 10) || compound.getInteger("Record") <= 0) {
            return;
        }
        Item record = LegacyIds.item(compound.getInteger("Record"));
        if (record != null) {
            compound.setTag("RecordItem", new ItemStack(record).writeToNBT(new NBTTagCompound()));
            compound.removeTag("Record");
        }
    }

    private static void fixFlowerPotTag(NBTTagCompound compound) {
        if (!compound.hasKey("Item", 99)) {
            return;
        }
        Item item = LegacyIds.item(compound.getInteger("Item"));
        ResourceLocation name = item == null ? null : Item.REGISTRY.getNameForObject(item);
        if (name != null) {
            compound.setString("Item", name.toString());
        }
    }

    private static void fixPistonTag(NBTTagCompound compound) {
        if (compound.hasKey("blockState", 10)) {
            IBlockState state = NBTUtil.readBlockState(compound.getCompoundTag("blockState"));
            compound.setInteger("blockId", Block.getIdFromBlock(state.getBlock()));
            compound.setInteger("blockData", state.getBlock().getMetaFromState(state));
        } else if (compound.hasKey("blockId", 99)) {
            Block block = LegacyIds.block(compound.getInteger("blockId"));
            if (block != null && block != Blocks.AIR) {
                IBlockState state = block.getStateFromMeta(compound.getInteger("blockData"));
                compound.setInteger("blockId", Block.getIdFromBlock(block));
                compound.setTag("blockState", NBTUtil.writeBlockState(new NBTTagCompound(), state));
            } else {
                compound.setInteger("blockId", 0);
            }
        }
    }

    private static void fixFallingBlockTag(NBTTagCompound compound) {
        if (!compound.hasKey("Block", 8)) {
            if (compound.hasKey("TileID", 99)) {
                compound.setInteger("Block", compound.getInteger("TileID"));
            } else if (compound.hasKey("Tile", 99)) {
                compound.setInteger("Block", compound.getByte("Tile") & 0xFF);
            } else {
                return;
            }
            fixBlockTag(compound, "Block", -1);
        }
        if (Block.getBlockFromName(compound.getString("Block")) == null) {
            compound.setString("Block", "minecraft:sand");
        }
    }

    /* A numeric block id under {@code key} becomes the block's name. */
    private static void fixBlockTag(NBTTagCompound compound, String key, int mask) {
        if (!compound.hasKey(key, 99)) {
            return;
        }
        Block block = LegacyIds.block(compound.getInteger(key) & mask);
        ResourceLocation name = block == null ? null : Block.REGISTRY.getNameForObject(block);
        if (name != null) {
            compound.setString(key, name.toString());
        }
    }

    private static void fixProfessionTag(NBTTagCompound compound) {
        if (compound.hasKey("ProfessionName", 8)) {
            VillagerRegistry.VillagerProfession profession = ForgeRegistries.VILLAGER_PROFESSIONS.getValue(
                new ResourceLocation(compound.getString("ProfessionName")));
            if (profession != null) {
                compound.setInteger("Profession", VillagerRegistry.getId(profession));
            }
        }
    }

    private static void normalizeEnchantmentList(NBTTagCompound tag, String listKey) {
        if (!tag.hasKey(listKey, 9)) {
            return;
        }
        NBTTagList list = tag.getTagList(listKey, 10);
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound entry = list.getCompoundTagAt(i);
            if (entry.hasKey("id", 99)) {
                int rawId = entry.getTagId("id") == 2 ? (entry.getShort("id") & 0xFFFF) : entry.getInteger("id");
                Enchantment ench = entry.hasKey("name", 8)
                    ? Enchantment.REGISTRY.getObject(new ResourceLocation(entry.getString("name")))
                    : LegacyIds.enchantment(rawId);
                if (ench != null) {
                    entry.setInteger("id", Enchantment.getEnchantmentID(ench));
                    ResourceLocation rl = Enchantment.REGISTRY.getNameForObject(ench);
                    if (rl != null) {
                        entry.setString("name", rl.toString());
                    }
                } else if (entry.getTagId("id") != 3) {
                    entry.setInteger("id", rawId);
                }
            }
        }
    }

    private static void fixBeaconEffectTag(NBTTagCompound compound, String nameKey, String idKey) {
        if (compound.hasKey(nameKey, 8)) {
            Potion potion = Potion.REGISTRY.getObject(new ResourceLocation(compound.getString(nameKey)));
            compound.setInteger(idKey, potion == null ? -1 : Potion.getIdFromPotion(potion));
        } else if (compound.hasKey(idKey, 99)) {
            int rawId = compound.getInteger(idKey);
            if (rawId > 0) {
                Potion potion = LegacyIds.potion(rawId);
                compound.setInteger(idKey, potion == null ? -1 : Potion.getIdFromPotion(potion));
                LegacyIds.writePotionName(compound, nameKey, potion);
            }
        }
    }

}
