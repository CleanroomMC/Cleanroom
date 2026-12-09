/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.command;

import com.cleanroommc.cleanroom.label.Labels;

import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.IFluidBlock;
import net.minecraftforge.fml.common.registry.EntityEntry;
import net.minecraftforge.fml.common.registry.EntityRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@code /view} shows what the game knows about the entity, block, or fluid in view, plus the biome at the player's
 * feet.
 */
public final class CommandView extends CommandBase {

    private static void entity(List<ITextComponent> lines, Entity entity) {
        lines.add(InfoLines.title(entity.getDisplayName().getFormattedText() + " at "
                        + position(entity.getPosition())));
        EntityEntry entry = EntityRegistry.getEntry(entity.getClass());
        lines.add(InfoLines.field("Entity",
                entry != null ? String.valueOf(entry.getRegistryName()) : entity.getClass().getName()));
        if (entity instanceof EntityLivingBase living) {
            lines.add(InfoLines.field("Health", String.format(Locale.ROOT, "%.1f / %.1f", living.getHealth(),
                            living.getMaxHealth())));
        }
        if (entry != null) {
            lines.add(InfoLines.labels(Labels.ENTITY, entry));
        }
        lines.add(InfoLines.nbt(entity.writeToNBT(new NBTTagCompound())));
    }

    private static void biome(List<ITextComponent> lines, World world, BlockPos pos) {
        Biome biome = world.getBiome(pos);
        lines.add(InfoLines.field("Biome", String.valueOf(biome.getRegistryName())));
        lines.add(InfoLines.labels(Labels.BIOME, biome));
    }

    private static @Nullable EntityHit rayTraceEntity(World world, EntityPlayer player, Vec3d eyes, Vec3d end) {
        AxisAlignedBB box = player.getEntityBoundingBox()
                .expand(end.x - eyes.x, end.y - eyes.y, end.z - eyes.z)
                .grow(1.0);
        Entity closest = null;
        double closestDistSq = Double.POSITIVE_INFINITY;
        for (Entity candidate : world.getEntitiesInAABBexcluding(player, box,
                e -> e != null
                        && !e.isDead
                        && !(e instanceof EntityPlayer other && other.isSpectator())
                        && !player.isRidingSameEntity(e))) {
            AxisAlignedBB bounds = candidate.getEntityBoundingBox().grow(candidate.getCollisionBorderSize());
            if (bounds.contains(eyes)) {
                return new EntityHit(candidate, 0.0);
            }
            RayTraceResult hit = bounds.calculateIntercept(eyes, end);
            if (hit == null) {
                continue;
            }
            double distSq = eyes.squareDistanceTo(hit.hitVec);
            if (distSq < closestDistSq) {
                closest = candidate;
                closestDistSq = distSq;
            }
        }
        return closest == null ? null : new EntityHit(closest, closestDistSq);
    }

    private static void block(List<ITextComponent> lines, World world, RayTraceResult hit, EntityPlayer player) {
        BlockPos pos = hit.getBlockPos();
        IBlockState state = world.getBlockState(pos);
        Block block = state.getBlock();
        ItemStack picked = block.getPickBlock(state, hit, world, pos, player);
        lines.add(InfoLines.title(block.getLocalizedName() + " at " + position(pos)));
        lines.add(InfoLines.field("State", Labels.BLOCK.name(state)));
        lines.add(InfoLines.field("Hardness", String.valueOf(state.getBlockHardness(world, pos))));
        String tool = block.getHarvestTool(state);
        if (tool != null) {
            lines.add(InfoLines.field("Tool", tool + " " + block.getHarvestLevel(state)));
        }
        if (!picked.isEmpty()) {
            lines.add(InfoLines.field("Item", Labels.ITEM.name(picked)));
        }
        lines.add(InfoLines.labels(Labels.BLOCK, state));
        TileEntity tile = world.getTileEntity(pos);
        if (tile != null) {
            lines.add(InfoLines.field("Tile entity", String.valueOf(TileEntity.getKey(tile.getClass()))));
            lines.add(InfoLines.nbt(tile.writeToNBT(new NBTTagCompound())));
        }
    }

    private static @Nullable Fluid fluid(Block block) {
        return block instanceof IFluidBlock fluidBlock
                ? fluidBlock.getFluid()
                : FluidRegistry.lookupFluidForBlock(block);
    }

    private static String position(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }

    @Override
    public String getName() {
        return "view";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/view";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (!(sender.getCommandSenderEntity() instanceof EntityPlayer player)) {
            throw new CommandException("Only a player can use /view");
        }
        World world = player.world;
        Vec3d eyes = new Vec3d(player.posX, player.posY + player.getEyeHeight(), player.posZ);
        double reach = player.getEntityAttribute(EntityPlayer.REACH_DISTANCE).getAttributeValue();
        Vec3d end = eyes.add(player.getLook(1).scale(reach));
        RayTraceResult block = world.rayTraceBlocks(eyes, end, false, true, false);
        RayTraceResult liquid = world.rayTraceBlocks(eyes, end, true, true, false);
        EntityHit entityHit = rayTraceEntity(world, player, eyes, end);
        double blockDistSq = block != null && block.typeOfHit == RayTraceResult.Type.BLOCK
                ? eyes.squareDistanceTo(block.hitVec)
                : Double.POSITIVE_INFINITY;
        List<ITextComponent> lines = new ArrayList<>();
        if (entityHit != null && entityHit.distanceSq() <= blockDistSq) {
            entity(lines, entityHit.entity());
        } else {
            if (block != null && block.typeOfHit == RayTraceResult.Type.BLOCK) {
                block(lines, world, block, player);
            }
            BlockPos fluidAt = liquid == null ? null : liquid.getBlockPos();
            Fluid fluid = fluidAt == null ? null : fluid(world.getBlockState(fluidAt).getBlock());
            if (fluid != null) {
                if (block != null && !fluidAt.equals(block.getBlockPos())) {
                    lines.add(InfoLines.title("In front of it at " + position(fluidAt)));
                }
                InfoLines.fluid(lines, fluid, 0);
            }
        }
        biome(lines, world, player.getPosition());
        InfoLines.send(sender, lines);
    }

    private record EntityHit(Entity entity, double distanceSq) { }

}
