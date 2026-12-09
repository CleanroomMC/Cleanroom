/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.profiler.client;

import com.cleanroommc.cleanroom.profiler.Profiler;

import org.jspecify.annotations.Nullable;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;

import java.util.List;

/**
 * {@code /profileclient start [seconds]}, {@code stop} and {@code show}, which time this client's frames on any
 * server.
 */
final class CommandProfileClient extends CommandBase {

    @Override
    public String getName() {
        return "profileclient";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/profileclient <start [seconds]|stop|show>";
    }

    @Override
    public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
        return true;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) {
            throw new WrongUsageException(getUsage(sender));
        }
        switch (args[0]) {
            case "start" -> {
                int seconds = args.length > 1 ? parseInt(args[1], 1, Profiler.MAX_SECONDS) : Profiler.DEFAULT_SECONDS;
                ProfilerClient.start(seconds);
                sender.sendMessage(new TextComponentString("Profiling this client for " + seconds
                                + " seconds. /profileclient stop ends it early."));
            }
            case "stop" -> ProfilerClient.stop();
            case "show" -> ProfilerClient.show();
            default -> throw new WrongUsageException(getUsage(sender));
        }
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args,
            @Nullable BlockPos target) {
        return args.length == 1 ? getListOfStringsMatchingLastWord(args, "start", "stop", "show") : List.of();
    }

}
