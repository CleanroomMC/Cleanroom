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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.event.EventHooks;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Kind;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Row;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Target;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.jspecify.annotations.Nullable;

import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.util.text.event.ClickEvent;
import net.minecraft.world.World;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Times what the server spends each tick and the client spends each frame, for {@code /profile} and
 * {@code /profileclient}. Holds at most one server capture and one client capture, and the game's hooks feed both.
 * <p>
 * A server capture starts and finishes on the server thread, at the end of a tick, so no listener or tick of the
 * server thread is in flight. A client capture does the same on the client thread at the end of a frame.
 * Use {@link ProfileReport#read} to read a saved capture.
 */
public final class Profiler {

    public static final int DEFAULT_SECONDS = 30;
    public static final int MAX_SECONDS = 600;

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss");
    private static final int SUMMARY_ROWS = 5;

    public static final Capture.Names NAMES = new Capture.Names() {

        @Override
        @SuppressWarnings("unchecked")
        public String type(Kind kind, Class<?> type) {
            Namespaced key = kind.blockEntity()
                    ? TileEntity.getKey((Class<? extends TileEntity>) type)
                    : EntityList.getKey((Class<? extends Entity>) type);
            return key == null ? type.getName() : key.toString();
        }

        @Override
        public String mod(String modId) {
            ModDescriptor mod = Mods.get(modId);
            return mod == null ? modId : mod.name();
        }

    };

    private static volatile @Nullable Capture server;
    private static volatile @Nullable Capture client;
    private static volatile boolean stopRequested;
    private static volatile Predicate<Thread> ignored = _ -> false;
    // Server thread only
    private static @Nullable Session session;
    private static @Nullable ProfileReport last;
    // Client thread only
    private static @Nullable Runnable clientFrameEnd;

    private Profiler() { }

    /**
     * Leaves the calls of matching threads out of server captures.
     */
    public static void ignoreThreads(Predicate<Thread> threads) {
        ignored = threads;
    }

    /**
     * Feeds the game's hooks to a client capture until {@link #releaseClient}. Client thread only.
     *
     * @param frameEnd runs at the end of each frame, outside every listener, where the capture may finish
     */
    public static void watchClient(Capture capture, Runnable frameEnd) {
        clientFrameEnd = frameEnd;
        client = capture;
    }

    public static void releaseClient() {
        client = null;
        clientFrameEnd = null;
    }

    public static void tickStart() {
        tickStart(server);
    }

    public static void tickEnd() {
        Capture current = server;
        Session running = session;
        if (current == null || running == null) {
            return;
        }
        current.tickEnd();
        if (stopRequested || current.elapsed() >= running.nanos || running.requesterLeft()) {
            finish(running);
        }
    }

    public static void clientTickStart() {
        tickStart(client);
    }

    public static void clientTickEnd() {
        Capture current = client;
        if (current != null) {
            current.tickEnd();
        }
    }

    public static void frameStart() {
        Capture current = client;
        if (current != null) {
            current.frameStart();
        }
    }

    public static void frameEnd() {
        Runnable frameEnd = clientFrameEnd;
        if (frameEnd != null) {
            frameEnd.run();
        }
    }

    /**
     * Whether a capture times the vanilla profiler's sections on this thread.
     */
    public static boolean sectioning() {
        return sectioned(server) || sectioned(client);
    }

    public static void sectionStart(String name) {
        sectionStart(server, name);
        sectionStart(client, name);
    }

    public static void sectionEnd() {
        sectionEnd(server);
        sectionEnd(client);
    }

    public static void objectStart(Object subject) {
        start(server, subject);
        start(client, subject);
    }

    public static void objectEnd(Object subject) {
        end(server, subject, false);
        end(client, subject, false);
    }

    /**
     * Around an entity's or block entity's special renderer.
     */
    public static void renderStart(Object subject) {
        start(client, subject);
    }

    public static void renderEnd(Object subject) {
        end(client, subject, true);
    }

    private static void tickStart(@Nullable Capture capture) {
        if (capture != null) {
            capture.tickStart();
        }
    }

    private static boolean sectioned(@Nullable Capture capture) {
        return capture != null && capture.onMainThread();
    }

    private static void sectionStart(@Nullable Capture capture, String name) {
        if (sectioned(capture)) {
            capture.sectionStart(name);
        }
    }

    private static void sectionEnd(@Nullable Capture capture) {
        if (sectioned(capture)) {
            capture.sectionEnd();
        }
    }

    private static void start(@Nullable Capture capture, Object subject) {
        if (capture != null && !(subject instanceof TileEntity tile && tile.getWorld() == null)) {
            capture.objectStart(subject);
        }
    }

    private static void end(@Nullable Capture capture, Object subject, boolean render) {
        if (capture == null) {
            return;
        }
        if (subject instanceof TileEntity tile) {
            World world = tile.getWorld();
            if (world != null) {
                BlockPos pos = tile.getPos();
                capture.objectEnd(tile, render ? Kind.BLOCK_ENTITY_RENDER : Kind.BLOCK_ENTITY, tile.getClass(),
                        world.provider.getDimension(), pos.toLong(), pos.getX(), pos.getY(), pos.getZ());
            } else {
                capture.objectDrop(tile);
            }
        } else if (subject instanceof Entity entity) {
            capture.objectEnd(entity, render ? Kind.ENTITY_RENDER : Kind.ENTITY, entity.getClass(), entity.dimension,
                    entity.getEntityId(), MathHelper.floor(entity.posX), MathHelper.floor(entity.posY),
                    MathHelper.floor(entity.posZ));
        }
    }

    /**
     * Drops a running server capture without a report.
     */
    public static void serverStopped() {
        Session running = session;
        session = null;
        server = null;
        last = null;
        if (running != null) {
            running.hook.close();
        }
    }

    static void start(MinecraftServer minecraft, ICommandSender sender, int seconds) throws CommandException {
        if (session != null) {
            throw new CommandException("A profile is already running, /profile stop ends it");
        }
        Capture started = new Capture(Target.SERVER, System::nanoTime, Thread.currentThread(), ignored, NAMES);
        UUID player = sender instanceof EntityPlayerMP each ? each.getUniqueID() : null;
        session = new Session(minecraft, started, EventHooks.around(started), player, player == null ? sender : null,
                seconds * 1_000_000_000L);
        stopRequested = false;
        server = started;
    }

    static void stop() throws CommandException {
        if (session == null) {
            throw new CommandException("No profile is running");
        }
        stopRequested = true;
    }

    static @Nullable ProfileReport last() {
        return last;
    }

    /**
     * @param show the command that opens the report, or null for a sender without a screen
     */
    public static void summary(ICommandSender sender, ProfileReport report, @Nullable Path file,
            @Nullable String show) {
        sender.sendMessage(text("Profile: " + report.headline(), TextFormatting.GOLD));
        boolean server = report.target() == Target.SERVER;
        long budget = Math.max(1, server ? report.ticks().mean() : report.frames().mean());
        String of = server ? "%.1f%% of a tick" : "%.1f%% of a frame";
        report.mods().stream().filter(row -> !row.worker()).limit(SUMMARY_ROWS).forEach(row -> {
            long each = report.per(row.self());
            sender.sendMessage(text(String.format(Locale.ROOT, "  %s  %s%s, " + of, row.name(),
                            ProfileReport.micros(each), report.unit(), each * 100.0 / budget),
                    TextFormatting.GRAY));
        });
        if (file != null) {
            sender.sendMessage(text("Saved to profiles/" + file.getFileName(), TextFormatting.GRAY));
        }
        if (show != null) {
            ITextComponent open = text("[Open the report]", TextFormatting.AQUA);
            open.getStyle().setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, show));
            sender.sendMessage(open);
        } else {
            for (Row row : report.listeners().subList(0, Math.min(SUMMARY_ROWS, report.listeners().size()))) {
                sender.sendMessage(text("  " + row.owner() + " " + row.name() + " on " + row.detail() + "  "
                                + ProfileReport.micros(report.per(row.total())) + report.unit(),
                        TextFormatting.GRAY));
            }
        }
    }

    /**
     * Saves a report to {@code profiles/} under {@code gameDir}.
     */
    public static @Nullable Path export(File gameDir, ProfileReport report) {
        String prefix = report.target() == Target.SERVER ? "profile-" : "client-profile-";
        Path file = gameDir.toPath()
                .resolve("profiles")
                .resolve(prefix + LocalDateTime.now().format(FILE_TIME) + ".txt");
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, report.lines());
            return file;
        } catch (IOException failure) {
            CleanroomLog.profiler().warn("Could not save the profile to {}", file, failure);
            return null;
        }
    }

    private static void finish(Session running) {
        session = null;
        server = null;
        running.hook.close();
        ProfileReport report = running.capture.stop();
        last = report;
        Path file = export(running.server.getDataDirectory(), report);
        ICommandSender requester = running.requester();
        if (requester != null) {
            summary(requester, report, file, requester instanceof EntityPlayerMP ? "/profile show" : null);
        }
    }

    private static ITextComponent text(String text, TextFormatting color) {
        ITextComponent component = new TextComponentString(text);
        component.getStyle().setColor(color);
        return component;
    }

    /**
     * @param player the requesting player, looked up again at the end because respawning replaces the entity
     * @param sender the requester when it is not a player
     */
    private record Session(MinecraftServer server,
            Capture capture,
            EventHooks.Hook hook,
            @Nullable UUID player,
            @Nullable ICommandSender sender,
            long nanos) {

        boolean requesterLeft() {
            return player != null && server.getPlayerList().getPlayerByUUID(player) == null;
        }

        @Nullable
        ICommandSender requester() {
            return player == null ? sender : server.getPlayerList().getPlayerByUUID(player);
        }

    }

}
