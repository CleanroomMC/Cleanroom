/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.MathHelper;
import net.minecraftforge.fml.client.config.GuiUtils;
import org.lwjgl.opengl.GL11;

/**
 * GL and drawing helpers shared by Cleanroom's screens and widgets.
 */
public final class UiDraw {

    private static final ResourceLocation BUTTON_TEXTURES = new ResourceLocation("textures/gui/widgets.png");
    private static final double PERIOD_PER_SCROLLED_PIXEL = 0.5D;
    private static final double MIN_SCROLL_PERIOD = 3.0D;

    private UiDraw() { }

    public static void enableAlphaBlend() {
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA,
                GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE,
                GlStateManager.DestFactor.ZERO);
    }

    public static void disableAlphaBlend() {
        GlStateManager.disableBlend();
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    /**
     * Creates a scissor test using minecraft screen coordinates instead of pixel coordinates.
     */
    public static void scissor(int screenX, int screenY, int boxWidth, int boxHeight) {
        Minecraft mc = Minecraft.getMinecraft();
        int scale = new ScaledResolution(mc).getScaleFactor();

        int x = screenX * scale;
        int y = mc.displayHeight - (screenY * scale + boxHeight * scale);
        int width = Math.max(0, boxWidth * scale);
        int height = Math.max(0, boxHeight * scale);

        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(x, y, width, height);
    }

    public static boolean isMouseWithin(int x, int y, int width, int height, int mouseX, int mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    /**
     * Draws Minecraft's stone button background.
     *
     * @param hoverState what {@code GuiButton.getHoverState} returns, 0 disabled, 1 idle, 2 hovered
     */
    public static void drawStoneBox(Minecraft mc, int x, int y, int width, int height, int hoverState, float depth) {
        mc.getTextureManager().bindTexture(BUTTON_TEXTURES);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GuiUtils.drawContinuousTexturedBox(x, y, 0, 46 + hoverState * 20, width, height, 200, 20, 2, depth);
    }

    /**
     * Draws a cover-cropped texture with alpha levels distributed evenly from top to bottom.
     *
     * @param alphaLevels at least two
     */
    public static void drawCoverFade(Minecraft mc, ResourceLocation texture, int textureWidth, int textureHeight, int x,
            int y, int width, int height, float depth, float... alphaLevels) {
        if (width <= 0 || height <= 0 || textureWidth <= 0 || textureHeight <= 0) {
            return;
        }

        mc.getTextureManager().bindTexture(texture);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);

        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        enableAlphaBlend();
        GlStateManager.disableAlpha();
        GlStateManager.shadeModel(GL11.GL_SMOOTH);

        double sourceAspect = textureWidth / (double) textureHeight;
        double targetAspect = width / (double) height;
        double u0 = 0.0D;
        double u1 = 1.0D;
        double v0 = 0.0D;
        double v1 = 1.0D;

        if (sourceAspect > targetAspect) {
            double visibleWidth = textureHeight * targetAspect;
            double crop = (textureWidth - visibleWidth) / 2.0D / textureWidth;
            u0 = crop;
            u1 = 1.0D - crop;
        } else if (sourceAspect < targetAspect) {
            double visibleHeight = textureWidth / targetAspect;
            double crop = (textureHeight - visibleHeight) / 2.0D / textureHeight;
            v0 = crop;
            v1 = 1.0D - crop;
        }

        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buffer = tess.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
        int segments = alphaLevels.length - 1;
        for (int i = 0; i < segments; i++) {
            double topProgress = i / (double) segments;
            double bottomProgress = (i + 1) / (double) segments;
            double topY = y + height * topProgress;
            double bottomY = y + height * bottomProgress;
            double topV = v0 + (v1 - v0) * topProgress;
            double bottomV = v0 + (v1 - v0) * bottomProgress;
            float topAlpha = alphaLevels[i];
            float bottomAlpha = alphaLevels[i + 1];

            buffer.pos(x, bottomY, depth).tex(u0, bottomV).color(1.0F, 1.0F, 1.0F, bottomAlpha).endVertex();
            buffer.pos(x + width, bottomY, depth).tex(u1, bottomV).color(1.0F, 1.0F, 1.0F, bottomAlpha).endVertex();
            buffer.pos(x + width, topY, depth).tex(u1, topV).color(1.0F, 1.0F, 1.0F, topAlpha).endVertex();
            buffer.pos(x, topY, depth).tex(u0, topV).color(1.0F, 1.0F, 1.0F, topAlpha).endVertex();
        }
        tess.draw();

        GlStateManager.shadeModel(GL11.GL_FLAT);
        GlStateManager.enableAlpha();
        disableAlphaBlend();
    }

    /**
     * Draws a string with a shadow, centered in a box, scrolling horizontally when it is too wide.
     */
    public static void drawScrollingString(FontRenderer font, String text, int minX, int minY, int maxX, int maxY,
            int color) {
        int textWidth = font.getStringWidth(text);
        int textY = (minY + maxY - 9) / 2 + 1;
        int boxWidth = maxX - minX;
        if (textWidth > boxWidth) {
            int overflow = textWidth - boxWidth;
            double time = Minecraft.getSystemTime() / 1000.0D;
            double period = Math.max(overflow * PERIOD_PER_SCROLLED_PIXEL, MIN_SCROLL_PERIOD);
            double progress = Math.sin((Math.PI / 2D) * Math.cos((Math.PI * 2D) * time / period)) / 2D + 0.5D;
            scissor(minX, minY, boxWidth, maxY - minY);
            font.drawStringWithShadow(text, minX - (int) (overflow * progress), textY, color);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
        } else {
            int centerX = MathHelper.clamp((minX + maxX) / 2, minX + textWidth / 2, maxX - textWidth / 2);
            font.drawStringWithShadow(text, centerX - textWidth / 2, textY, color);
        }
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

}
