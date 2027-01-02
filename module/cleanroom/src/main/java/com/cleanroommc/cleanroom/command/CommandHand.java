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
import com.cleanroommc.cleanroom.label.NbtTest;
import com.cleanroommc.cleanroom.unify.Unification;

import net.minecraft.block.Block;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemFood;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.util.text.ITextComponent;
import net.minecraftforge.fluids.FluidUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * {@code /hand} shows what the game knows about the held stack, the main hand first: its names, NBT, labels of every
 * kind that applies, unification, and what it does as food, fuel and a tool.
 */
public final class CommandHand extends CommandBase {

    private static List<ITextComponent> lines(ItemStack stack) {
        Item item = stack.getItem();
        List<ITextComponent> lines = new ArrayList<>();
        lines.add(InfoLines.title(stack.getDisplayName() + " x" + stack.getCount()));
        lines.add(InfoLines.field("Name", Labels.ITEM.name(stack)));
        lines.add(InfoLines.field("Translation key", stack.getTranslationKey() + ".name"));
        lines.add(InfoLines.field("Stack",
                stack.getCount() + "/" + stack.getMaxStackSize()
                        + (stack.isItemStackDamageable()
                                ? ", damage " + stack.getItemDamage() + "/" + stack.getMaxDamage()
                                : "")));
        lines.add(InfoLines.nbt(stack.getTagCompound()));
        if (stack.getTagCompound() != null && !stack.getTagCompound().isEmpty()) {
            lines.add(InfoLines.field("Label element",
                    Labels.ITEM.name(stack) + NbtTest.contains(stack.getTagCompound())));
        }
        lines.add(InfoLines.labels(Labels.ITEM, stack));
        if (item instanceof ItemBlock itemBlock) {
            Block block = itemBlock.getBlock();
            lines.add(InfoLines.labels(Labels.BLOCK, block.getStateFromMeta(item.getMetadata(stack.getMetadata()))));
        }
        InfoLines.fluid(lines, FluidUtil.getFluidContained(stack));
        Unification unification = Unification.live();
        if (unification.of(stack) != null) {
            StringJoiner unified = new StringJoiner(", ");
            for (Unification.Unified label : unification) {
                if (label.has(stack)) {
                    unified.add(label.label() + " - " + Labels.ITEM.name(label.main()));
                }
            }
            lines.add(InfoLines.field("Unified", unified.toString()));
        }
        if (item instanceof ItemFood food) {
            lines.add(InfoLines.field("Food",
                    food.getHealAmount(stack) + " hunger, " + food.getSaturationModifier(stack) + " saturation"));
        }
        int burn = TileEntityFurnace.getItemBurnTime(stack);
        if (burn > 0) {
            lines.add(InfoLines.field("Burn time", burn + " ticks"));
        }
        StringJoiner tools = new StringJoiner(", ");
        item.getToolClasses(stack)
                .forEach(tool -> tools.add(tool + " " + item.getHarvestLevel(stack, tool, null, null)));
        if (tools.length() > 0) {
            lines.add(InfoLines.field("Tools", tools.toString()));
        }
        return lines;
    }

    @Override
    public String getName() {
        return "hand";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/hand";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (!(sender.getCommandSenderEntity() instanceof EntityLivingBase living)) {
            throw new CommandException("Only a living entity holds items");
        }
        ItemStack stack = living.getHeldItemMainhand().isEmpty()
                ? living.getHeldItemOffhand()
                : living.getHeldItemMainhand();
        if (stack.isEmpty()) {
            throw new CommandException("Hold an item to show it");
        }
        InfoLines.send(sender, lines(stack));
    }

}
