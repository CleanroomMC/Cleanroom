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

import com.cleanroommc.cleanroom.common.CleanroomContainer;
import com.cleanroommc.cleanroom.event.EventHooks;
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.profiler.Capture;
import com.cleanroommc.cleanroom.profiler.ProfileReport;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Spot;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Target;
import com.cleanroommc.cleanroom.profiler.Profiler;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.command.CommandException;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.RenderWorldLastEvent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Runs client captures for {@code /profileclient}, opens report screens and outlines the shown report's slowest
 * positions in the world.
 * <p>
 * The outline only draws what the client already has. Entities are found by their network id, and block entities
 * are drawn at their position.
 */
public final class ProfilerClient {

    private static final double RANGE = 128;
    private static final double LABEL_RANGE = 32;
    private static final int MAX_LABELS = 24;

    static boolean outline;

    // Client thread only
    private static @Nullable ProfileReport shown;
    private static @Nullable NetHandlerPlayClient connection;
    private static @Nullable Capture capture;
    private static EventHooks.@Nullable Hook hook;
    private static long nanos;
    private static boolean stopRequested;
    private static @Nullable ProfileReport last;

    private ProfilerClient() { }

    public static void init() {
        // `preInit` runs on the client thread, and the predicate is also asked about the poster of a pool worker's call
        Thread client = Thread.currentThread();
        Profiler.ignoreThreads(thread -> thread == client);
        // No mod is active outside loading, the outline belongs to Cleanroom
        Events.on(RenderWorldLastEvent.class)
                .in(EventSubscription.Group.defaultGroup(CleanroomContainer.instance()))
                .listen(ProfilerClient::renderWorldLast);
        ClientCommandHandler.instance.registerCommand(new CommandProfileClient());
    }

    /**
     * Any thread.
     */
    public static void received(ProfileReport received, boolean open) {
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.addScheduledTask(() -> {
            if (open) {
                open(received);
            }
        });
    }

    static void start(int seconds) throws CommandException {
        if (capture != null) {
            throw new CommandException("A client profile is already running, /profileclient stop ends it");
        }
        Thread main = Thread.currentThread();
        Capture started = new Capture(Target.CLIENT, System::nanoTime, main, thread -> thread != main, Profiler.NAMES);
        hook = EventHooks.around(started);
        capture = started;
        nanos = seconds * 1_000_000_000L;
        stopRequested = false;
        Profiler.watchClient(started, ProfilerClient::frameEnd);
    }

    static void stop() throws CommandException {
        if (capture == null) {
            throw new CommandException("No client profile is running");
        }
        stopRequested = true;
    }

    static void show() throws CommandException {
        if (last == null) {
            throw new CommandException("No client profile yet, /profileclient start takes one");
        }
        open(last);
    }

    private static void renderWorldLast(RenderWorldLastEvent event) {
        ProfileReport report = current();
        Minecraft minecraft = Minecraft.getMinecraft();
        if (!outline || report == null || report.spots().isEmpty() || minecraft.world == null) {
            return;
        }
        RenderManager view = minecraft.getRenderManager();
        int dimension = minecraft.world.provider.getDimension();
        long slowest = Math.max(1, report.spots().getFirst().total());
        List<Label> labels = new ArrayList<>();

        GlStateManager.pushMatrix();
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableDepth();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA,
                GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE,
                GlStateManager.DestFactor.ZERO);
        GlStateManager.glLineWidth(2);
        for (Spot spot : report.spots()) {
            if (spot.dimension() != dimension) {
                continue;
            }
            AxisAlignedBB box = box(minecraft, spot, event.getPartialTicks());
            if (box == null) {
                continue;
            }
            double x = (box.minX + box.maxX) / 2;
            double z = (box.minZ + box.maxZ) / 2;
            double distance = Math.sqrt(view.getDistanceToCamera(x, box.maxY, z));
            if (distance > RANGE) {
                continue;
            }
            float heat = (float) Math.sqrt(spot.total() / (double) slowest);
            AxisAlignedBB local = box.grow(0.01).offset(-view.viewerPosX, -view.viewerPosY, -view.viewerPosZ);
            RenderGlobal.renderFilledBox(local, heat, 1 - heat, 0, 0.15F);
            RenderGlobal.drawSelectionBoundingBox(local, heat, 1 - heat, 0, 0.9F);
            if (distance <= LABEL_RANGE) {
                labels.add(new Label(spot, x, box.maxY, z, distance));
            }
        }
        GlStateManager.glLineWidth(1);
        GlStateManager.enableTexture2D();

        labels.sort(Comparator.comparingDouble(Label::distance));
        boolean frontal = minecraft.gameSettings.thirdPersonView == 2;
        for (Label label : labels.subList(0, Math.min(labels.size(), MAX_LABELS))) {
            EntityRenderer.drawNameplate(minecraft.fontRenderer,
                    label.spot.name() + "  " + ProfileReport.micros(report.per(label.spot.total())) + report.unit(),
                    (float) (label.x - view.viewerPosX), (float) (label.y + 0.5 - view.viewerPosY),
                    (float) (label.z - view.viewerPosZ), 0, view.playerViewY, view.playerViewX, frontal, false);
        }

        // `drawNameplate` leaves lighting on
        GlStateManager.disableLighting();
        GlStateManager.enableDepth();
        GlStateManager.disableBlend();
        GlStateManager.color(1, 1, 1, 1);
        GlStateManager.popMatrix();
    }

    /**
     * Leaving the world ends the capture early.
     */
    private static void frameEnd() {
        Capture running = capture;
        Minecraft minecraft = Minecraft.getMinecraft();
        if (running == null || !stopRequested && running.elapsed() < nanos && minecraft.world != null) {
            return;
        }
        Profiler.releaseClient();
        capture = null;
        hook.close();
        hook = null;
        ProfileReport report = running.stop();
        last = report;
        Path file = Profiler.export(minecraft.gameDir, report);
        if (minecraft.player != null) {
            Profiler.summary(minecraft.player, report, file, "/profileclient show");
        }
    }

    private static void open(ProfileReport report) {
        Minecraft minecraft = Minecraft.getMinecraft();
        shown = report;
        connection = minecraft.getConnection();
        minecraft.displayGuiScreen(new ProfileScreen(report));
    }

    private static @Nullable ProfileReport current() {
        if (shown != null && Minecraft.getMinecraft().getConnection() != connection) {
            shown = null;
            outline = false;
        }
        return shown;
    }

    private static @Nullable AxisAlignedBB box(Minecraft minecraft, Spot spot, float partialTicks) {
        if (spot.kind().blockEntity()) {
            return new AxisAlignedBB(new BlockPos(spot.x(), spot.y(), spot.z()));
        }
        Entity entity = minecraft.world.getEntityByID(spot.entityId());
        if (entity == null) {
            return null;
        }
        return entity.getEntityBoundingBox()
                .offset((entity.lastTickPosX - entity.posX) * (1 - partialTicks),
                        (entity.lastTickPosY - entity.posY) * (1 - partialTicks),
                        (entity.lastTickPosZ - entity.posZ) * (1 - partialTicks));
    }

    private record Label(Spot spot, double x, double y, double z, double distance) { }

}
