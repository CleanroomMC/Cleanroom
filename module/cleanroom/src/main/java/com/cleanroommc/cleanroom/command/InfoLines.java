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

import com.cleanroommc.cleanroom.label.Label;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labelable;
import com.cleanroommc.cleanroom.label.Labels;

import org.jspecify.annotations.Nullable;

import net.minecraft.command.ICommandSender;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.util.text.event.ClickEvent;
import net.minecraft.util.text.event.HoverEvent;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;

import java.util.List;
import java.util.Set;

/**
 * Chat lines {@code /hand} and {@code /view} share. Clicking a value puts it in the chat box to copy, and clicking a
 * label lists its elements.
 */
final class InfoLines {

    private static final int MAX_VALUE = 2048;

    private InfoLines() { }

    static void send(ICommandSender sender, List<ITextComponent> lines) {
        lines.forEach(sender::sendMessage);
    }

    static ITextComponent title(String text) {
        ITextComponent line = new TextComponentString(text);
        line.getStyle().setColor(TextFormatting.GOLD);
        return line;
    }

    static ITextComponent field(String name, String value) {
        ITextComponent line = new TextComponentString(name + ": ");
        line.getStyle().setColor(TextFormatting.GRAY);
        line.appendSibling(copyable(value));
        return line;
    }

    static ITextComponent nbt(@Nullable NBTTagCompound tag) {
        return tag == null || tag.isEmpty() ? field("NBT", "none") : field("NBT", tag.toString());
    }

    static <T> ITextComponent labels(Labelable<T> kind, T element) {
        LabelIndex<T> index = kind.live();
        Set<Label<T>> set = index.of(element);
        ITextComponent line = new TextComponentString(kind.path() + " labels (" + set.size() + "): ");
        line.getStyle().setColor(TextFormatting.GRAY);
        if (set.isEmpty()) {
            line.appendSibling(new TextComponentString("none"));
            return line;
        }
        int i = 0;
        for (Label<T> label : set) {
            if (i++ > 0) {
                line.appendSibling(new TextComponentString(", "));
            }
            line.appendSibling(label(kind, label, index.test(label, element)));
        }
        return line;
    }

    static void fluid(List<ITextComponent> lines, Fluid fluid, int amount) {
        lines.add(field("Fluid", fluid.getName() + (amount > 0 ? " " + amount + " mB" : "")));
        lines.add(labels(Labels.FLUID, fluid));
    }

    static void fluid(List<ITextComponent> lines, @Nullable FluidStack fluid) {
        if (fluid != null && fluid.getFluid() != null) {
            fluid(lines, fluid.getFluid(), fluid.amount);
        }
    }

    /**
     * @param test the element whose NBT test took the stack, null when its item and meta did
     */
    private static <T> ITextComponent label(Labelable<T> kind, Label<T> label, @Nullable String test) {
        String kindId = kind.namespace().equals("minecraft") ? kind.path() : kind.namespace() + ":" + kind.path();
        ITextComponent part = new TextComponentString(label.toString());
        part.getStyle()
                .setColor(TextFormatting.AQUA)
                .setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                        "/strata labels list " + kindId + " " + label.id()))
                .setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        new TextComponentString((test == null ? "" : "Through " + test + "\n") + "List its elements")));
        return part;
    }

    private static ITextComponent copyable(String value) {
        // A chat packet holds 32767 bytes and takes the value twice, escaped
        // The chat box takes far less
        if (value.length() > MAX_VALUE) {
            value = value.substring(0, MAX_VALUE) + "...";
        }
        ITextComponent part = new TextComponentString(value);
        part.getStyle()
                .setColor(TextFormatting.WHITE)
                .setClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, value))
                .setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        new TextComponentString("Put it in the chat box")));
        return part;
    }

}
