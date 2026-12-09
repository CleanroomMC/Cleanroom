/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client;

import com.cleanroommc.cleanroom.common.CleanroomContainer;
import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2LongMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiDownloadTerrain;
import net.minecraft.client.gui.GuiScreenWorking;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.multiplayer.GuiConnecting;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.ProgressManager;
import net.minecraftforge.fml.common.ProgressManager.ProgressBar;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.opengl.GL11;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Fades a loading screen over the game while anything reloads after startup: resource reloads, Forge progress bars
 * and Strata reloads on either side. A reload that blocks the game thread draws its own frames over the last game
 * frame, and the fade out runs over the live game once it returns.
 */
public final class ReloadOverlay {

    private static final long GRACE = 100_000_000L;
    private static final long FADE_IN = 200_000_000L;
    private static final long FADE_OUT = 300_000_000L;
    private static final long FRAME = 16_000_000L;
    private static final int BAR_WIDTH = 200;

    /**
     * All state is game thread only
     */
    private static long since = -1;
    private static long ended = -1;
    private static float alphaAtEnd;
    private static float shown;
    private static String message = "";
    private static long lastFrame;
    private static boolean drawing;
    private static Set<ProgressBar> unpopped = Set.of();

    private static final Obj2LongMap<String> TOOK = Obj2LongMap.create();

    private static String outer = "";
    private static String kind = "";
    private static long startedAt;

    private ReloadOverlay() { }

    public static void install() {
        // A bar that loading never popped sits full above every later one
        unpopped = new HashSet<>();
        ProgressManager.barIterator().forEachRemaining(unpopped::add);
        if (!unpopped.isEmpty()) {
            CleanroomLog.main()
                    .warn("Loading left progress bars unpopped: {}",
                            unpopped.stream()
                                    .map(bar -> bar.getTitle() + " " + bar.getStep() + "/" + bar.getSteps())
                                    .toList());
        }
        ProgressManager.setListener(new ProgressManager.Listener() {

            @Override
            public void onPush(ProgressBar bar) {
                pump();
            }

            @Override
            public void onStep(ProgressBar bar) {
                pump();
            }

            @Override
            public void onPop(ProgressBar bar) {
                pump();
            }

        });
        StrataSystem.clientPipeline().whileWaiting(ReloadOverlay::pump);
        // No mod is active once loading finished
        Events.on(TickEvent.RenderTickEvent.class)
                .at(Priority.LOWEST)
                .in(EventSubscription.Group.defaultGroup(CleanroomContainer.instance()))
                .listen(ReloadOverlay::renderTick);
    }

    private static void renderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END || drawing) {
            return;
        }
        float alpha = update(System.nanoTime());
        if (alpha > 0) {
            Minecraft minecraft = Minecraft.getMinecraft();
            minecraft.entityRenderer.setupOverlayRendering();
            draw(minecraft, new ScaledResolution(minecraft), alpha, true);
        }
    }

    /**
     * Draws a frame while a reload holds the game thread.
     */
    static void pump() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (drawing || !minecraft.isCallingFromMinecraftThread()) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastFrame < FRAME) {
            return;
        }
        float alpha = update(now);
        if (alpha > 0) {
            frame(minecraft, alpha);
        }
    }

    /**
     * Leaves GL as the blocked work had it, since the work may be halfway through an upload.
     */
    private static void frame(Minecraft minecraft, float alpha) {
        lastFrame = System.nanoTime();
        drawing = true;
        SavedGlState saved = SavedGlState.save(minecraft.getFramebuffer());
        try {
            ScaledResolution resolution = new ScaledResolution(minecraft);
            Framebuffer framebuffer = minecraft.getFramebuffer();
            framebuffer.unbindFramebuffer();
            GlStateManager.viewport(0, 0, minecraft.displayWidth, minecraft.displayHeight);
            if (OpenGlHelper.isFramebufferEnabled()) {
                framebuffer.framebufferRender(minecraft.displayWidth, minecraft.displayHeight);
            } else {
                GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            }
            GlStateManager.clear(GL11.GL_DEPTH_BUFFER_BIT);
            minecraft.entityRenderer.setupOverlayRendering();
            draw(minecraft, resolution, alpha, cached(minecraft, Gui.OPTIONS_BACKGROUND));
            minecraft.updateDisplay();
        } finally {
            saved.restore(minecraft.getFramebuffer());
            drawing = false;
        }
    }

    /**
     * Follows the running work, and returns the overlay's opacity.
     */
    private static float update(long now) {
        float progress = progress();
        if (progress >= 0) {
            if (since < 0) {
                since = now + GRACE;
                shown = 0;
                startedAt = now;
                kind = outer;
            } else if (ended >= 0) {
                // Work came back during the fade out, fade in resumes as is
                since = now - (long) (fading(now) * FADE_IN);
                ended = -1;
            }
            // Steps take uneven time, use the duration of the last reload if there is one
            long took = TOOK.getOrDefault(kind, -1);
            shown = Math.max(shown, took < 0 ? progress : Math.min(0.99F, (now - startedAt) / (float) took));
        } else if (since >= 0 && ended < 0) {
            TOOK.put(kind, now - startedAt);
            shown = 1;
            alphaAtEnd = Math.clamp((now - since) / (float) FADE_IN, 0, 1);
            ended = now;
        }
        if (since < 0) {
            return 0;
        }
        if (ended < 0) {
            return Math.clamp((now - since) / (float) FADE_IN, 0, 1);
        }
        float alpha = fading(now);
        if (alpha <= 0) {
            since = -1;
            ended = -1;
        }
        return alpha;
    }

    private static float fading(long now) {
        return alphaAtEnd * Math.max(0, 1 - (now - ended) / (float) FADE_OUT);
    }

    /**
     * Nested Forge bars each refine the step of the bar above them, and a Strata reload refines the innermost step.
     *
     * @return from 0 to 1, or -1 when nothing runs
     */
    private static float progress() {
        Minecraft minecraft = Minecraft.getMinecraft();
        // Joining a world has its own loading screens
        if (minecraft.currentScreen instanceof GuiDownloadTerrain
                || minecraft.currentScreen instanceof GuiConnecting
                || minecraft.currentScreen instanceof GuiScreenWorking) {
            return -1;
        }
        float done = 0;
        float span = 1;
        boolean running = false;
        ProgressBar inner = null;
        for (Iterator<ProgressBar> bars = ProgressManager.barIterator(); bars.hasNext();) {
            ProgressBar bar = bars.next();
            if (unpopped.contains(bar)) {
                continue;
            }
            if (!running) {
                outer = bar.getTitle();
            }
            running = true;
            inner = bar;
            if (bar.getSteps() > 0) {
                done += span * Math.max(0, bar.getStep() - 1) / bar.getSteps();
                span /= bar.getSteps();
            }
        }
        float strata = StrataSystem.clientPipeline().progress();
        // A server reload while the world loads belongs to the world loading screen
        if (strata < 0 && minecraft.player != null && minecraft.isIntegratedServerRunning()) {
            strata = StrataSystem.pipeline().progress();
        }
        if (strata >= 0) {
            if (!running) {
                outer = "Strata";
            }
            running = true;
            done += span * strata;
        }
        if (inner != null) {
            message = inner.getMessage().isEmpty() ? inner.getTitle() : inner.getTitle() + ": " + inner.getMessage();
        } else if (strata >= 0) {
            message = "Strata";
        }
        return running ? done : -1;
    }

    private static boolean cached(Minecraft minecraft, ResourceLocation texture) {
        // `null` for one never bound, which the texture manager would load in the middle of its own reload
        return minecraft.getTextureManager().getTexture(texture) != null;
    }

    private static void draw(Minecraft minecraft, ScaledResolution resolution, float alpha, boolean textured) {
        int width = resolution.getScaledWidth();
        int height = resolution.getScaledHeight();
        int opacity = Math.round(alpha * 255);
        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();

        GlStateManager.disableLighting();
        GlStateManager.disableFog();
        GlStateManager.disableDepth();
        GlStateManager.disableAlpha();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA,
                GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE,
                GlStateManager.DestFactor.ZERO);
        GlStateManager.color(1, 1, 1, 1);

        if (textured) {
            minecraft.getTextureManager().bindTexture(Gui.OPTIONS_BACKGROUND);
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
            buffer.pos(0, height, 0).tex(0, height / 32.0).color(64, 64, 64, opacity).endVertex();
            buffer.pos(width, height, 0).tex(width / 32.0, height / 32.0).color(64, 64, 64, opacity).endVertex();
            buffer.pos(width, 0, 0).tex(width / 32.0, 0).color(64, 64, 64, opacity).endVertex();
            buffer.pos(0, 0, 0).tex(0, 0).color(64, 64, 64, opacity).endVertex();
            tessellator.draw();
        }

        int left = width / 2 - BAR_WIDTH / 2;
        int top = height / 2 + 8;
        int filled = Math.round(shown * BAR_WIDTH);
        GlStateManager.disableTexture2D();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        if (!textured) {
            // About what the dimmed dirt averages to
            quad(buffer, 0, 0, width, height, 34, 24, 17, opacity);
        }
        quad(buffer, left, top, BAR_WIDTH, 2, 128, 128, 128, opacity);
        quad(buffer, left, top, filled, 2, 128, 255, 128, opacity);
        tessellator.draw();
        GlStateManager.enableTexture2D();

        // The font renderer draws a colour without alpha bits as opaque
        if (opacity >= 8) {
            FontRenderer font = minecraft.fontRenderer;
            int color = opacity << 24 | 0xFFFFFF;
            String title = I18n.format("cleanroom.reload.title");
            font.drawStringWithShadow(title, (width - font.getStringWidth(title)) / 2F, height / 2F - 12, color);
            String line = font.trimStringToWidth(message, width - 20);
            font.drawStringWithShadow(line, (width - font.getStringWidth(line)) / 2F, top + 8, color & 0xFFA0A0A0);
        }

        GlStateManager.enableAlpha();
        GlStateManager.enableDepth();
    }

    private static void quad(BufferBuilder buffer, int x, int y, int width, int height, int red, int green, int blue,
            int alpha) {
        buffer.pos(x, y, 0).color(red, green, blue, alpha).endVertex();
        buffer.pos(x, y + height, 0).color(red, green, blue, alpha).endVertex();
        buffer.pos(x + width, y + height, 0).color(red, green, blue, alpha).endVertex();
        buffer.pos(x + width, y, 0).color(red, green, blue, alpha).endVertex();
    }

}
