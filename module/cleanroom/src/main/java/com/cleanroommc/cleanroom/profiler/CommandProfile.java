/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.profiler;

import com.cleanroommc.vectra.api.map.objs.Obj2LongMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;

import java.util.List;
import java.util.UUID;

/**
 * {@code /profile start [seconds]}, {@code /profile stop} and {@code /profile show}. Operators may run it.
 */
public final class CommandProfile extends CommandBase {

    private static final long SHOW_COOLDOWN = 2_000_000_000L;

    // Server thread only
    private final Obj2LongMap<UUID> shown = Obj2LongMap.create();

    @Override
    public String getName() {
        return "profile";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/profile <start [seconds]|stop|show>";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) {
            throw new WrongUsageException(getUsage(sender));
        }
        switch (args[0]) {
            case "start" -> {
                int seconds = args.length > 1 ? parseInt(args[1], 1, Profiler.MAX_SECONDS) : Profiler.DEFAULT_SECONDS;
                Profiler.start(server, sender, seconds);
                sender.sendMessage(new TextComponentString("Profiling the server for " + seconds
                                + " seconds. /profile stop ends it early."));
            }
            case "stop" -> Profiler.stop();
            case "show" -> show(sender);
            default -> throw new WrongUsageException(getUsage(sender));
        }
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args,
            @Nullable BlockPos target) {
        return args.length == 1 ? getListOfStringsMatchingLastWord(args, "start", "stop", "show") : List.of();
    }

    private void show(ICommandSender sender) throws CommandException {
        ProfileReport report = Profiler.last();
        if (report == null) {
            throw new CommandException("No profile yet, /profile start takes one");
        }
        if (!(sender instanceof EntityPlayerMP player)) {
            Profiler.summary(sender, report, null, null);
            return;
        }
        long now = System.nanoTime();
        UUID id = player.getUniqueID();
        if (shown.containsKey(id) && now - shown.get(id) < SHOW_COOLDOWN) {
            throw new CommandException("The report is on its way, wait a moment");
        }
        shown.put(id, now);
        ReportMessage.send(player, report, true);
    }

}
