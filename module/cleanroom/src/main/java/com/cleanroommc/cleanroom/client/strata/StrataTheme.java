/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.strata;

import com.cleanroommc.cleanroom.client.ui.UiDraw;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.ForgeVersion;
import org.lwjgl.opengl.GL11;

/**
 * Colors and drawing helpers for the Strata UI.
 */
final class StrataTheme {

    // Surfaces (neutral translucent dark overlays over Minecraft's dirt background)
    public static final int SURFACE_BAR = 0x88000000;
    public static final int SURFACE_PANE = 0x55000000;
    public static final int SURFACE_CARD = 0x55000000;
    public static final int SURFACE_CARD_HOVER = 0x77000000;
    public static final int SURFACE_INSET = 0x77000000;
    // Borders and hairlines
    public static final int BORDER_SUBTLE = 0xFF555555;
    public static final int BORDER_ACTIVE = 0xFF808080;
    public static final int HAIRLINE = 0xFF404040;
    // A row of clearance above the glyphs and below the descenders, inside the border
    public static final int PILL_HEIGHT = 12;
    // Typography
    public static final int TEXT_PRIMARY = 0xFFFFFFFF;
    public static final int TEXT_SECONDARY = 0xFFE0E0E0;
    public static final int TEXT_MUTED = 0xFFA0A0A0;
    public static final int TEXT_DIM = 0xFF808080;
    // Semantic layer accents
    public static final int ACCENT_MODS = 0xFF6CD4A0;
    public static final int ACCENT_MODS_TINT = 0x266CD4A0;
    public static final int ACCENT_STRATA = 0xFF8AB9E8;
    public static final int ACCENT_RESOURCES = 0xFFE8C38A;
    public static final int DANGER = 0xFFE87A7A;
    public static final int DANGER_TINT = 0x33E85555;
    public static final int APPLY_GREEN = 0xFF56C271;

    /**
     * 10 by 10 sprites on a 64 by 64 sheet.
     */
    static final ResourceLocation ICONS = new ResourceLocation("cleanroom", "textures/gui/icons.png");

    private static final ResourceLocation VERSION_CHECK_ICONS = new ResourceLocation("forge",
            "textures/gui/version_check_icons.png");
    private static final int[] EMBLEM_OFFSETS = { 2, 0, 1 };
    private static final int[] EMBLEM_WIDTH_DELTAS = { -2, 0, -1 };
    private static final int[] EMBLEM_COLORS = { ACCENT_STRATA, ACCENT_RESOURCES, ACCENT_MODS };
    private static final int[] EMBLEM_HOVER_ALPHAS = { 110, 95, 85 };
    private static final int[] EMBLEM_ALPHAS = { 70, 55, 50 };

    private StrataTheme() { }

    public static int withAlpha(int color, int alpha) {
        return (Math.clamp(alpha, 0, 255) << 24) | (color & 0x00FFFFFF);
    }

    public static int opaque(int color) {
        return (color & 0xFF000000) == 0 ? (0xFF000000 | color) : color;
    }

    public static int brighten(int color, int delta) {
        int a = (color >>> 24) & 0xFF;
        int r = Math.clamp(((color >>> 16) & 0xFF) + delta, 0, 255);
        int g = Math.clamp(((color >>> 8) & 0xFF) + delta, 0, 255);
        int b = Math.clamp((color & 0xFF) + delta, 0, 255);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static void drawVerticalGradient(int left, int top, int right, int bottom, int topColor, int bottomColor) {
        drawGradient(left, top, right, bottom, topColor, topColor, bottomColor, bottomColor);
    }

    public static void drawHorizontalGradient(int left, int top, int right, int bottom, int leftColor, int rightColor) {
        drawGradient(left, top, right, bottom, leftColor, rightColor, leftColor, rightColor);
    }

    public static void drawPanel(int left, int top, int right, int bottom, int fillColor, int borderColor) {
        if (left >= right || top >= bottom) {
            return;
        }
        Gui.drawRect(left, top, right, bottom, fillColor);
        drawBorder(left, top, right, bottom, borderColor);
    }

    public static void drawBorder(int left, int top, int right, int bottom, int borderColor) {
        if (left >= right || top >= bottom) {
            return;
        }
        Gui.drawRect(left, top, right, top + 1, borderColor);
        Gui.drawRect(left, bottom - 1, right, bottom, borderColor);
        Gui.drawRect(left, top + 1, left + 1, bottom - 1, borderColor);
        Gui.drawRect(right - 1, top + 1, right, bottom - 1, borderColor);
    }

    public static void drawAccentBar(int x, int top, int bottom, int width, int color) {
        Gui.drawRect(x, top, x + width, bottom, color);
    }

    public static int drawPill(FontRenderer font, String text, int x, int y, int bgColor, int borderColor,
            int textColor) {
        int width = pillWidth(font, text);
        drawPanel(x, y, x + width, y + PILL_HEIGHT, bgColor, borderColor);
        font.drawStringWithShadow(text, x + 4, y + 2, textColor);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        return width;
    }

    public static int drawAccentPill(FontRenderer font, String text, int x, int y, int accent) {
        return drawPill(font, text, x, y, withAlpha(accent, 42), withAlpha(accent, 160), accent);
    }

    public static int pillWidth(FontRenderer font, String text) {
        // The string width already ends in a blank column, so the right padding is one short of the left
        return font.getStringWidth(text) + 7;
    }

    /**
     * Draws the Strata emblem.
     */
    public static void drawStrataEmblem(int x, int y, int size, boolean hovered) {
        int layerHeight = Math.max(2, size / 5);
        int gap = Math.max(1, (size - layerHeight * 3) / 2);
        int startY = y + (size - (layerHeight * 3 + gap * 2)) / 2;

        for (int i = 0; i < 3; i++) {
            int layerX = x + EMBLEM_OFFSETS[i];
            int layerY = startY + i * (layerHeight + gap);
            int layerWidth = Math.max(4, size + EMBLEM_WIDTH_DELTAS[i]);
            int color = hovered ? brighten(EMBLEM_COLORS[i], 28) : EMBLEM_COLORS[i];
            int highlightAlpha = hovered ? EMBLEM_HOVER_ALPHAS[i] : EMBLEM_ALPHAS[i];
            Gui.drawRect(layerX, layerY, layerX + layerWidth, layerY + layerHeight, color);
            Gui.drawRect(layerX, layerY, layerX + layerWidth, layerY + 1, withAlpha(0xFFFFFFFF, highlightAlpha));
        }
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    /**
     * Draws Forge's 8 by 8 update check icon.
     */
    static void drawUpdateIcon(Minecraft mc, ForgeVersion.Status status, int x, int y) {
        int v = status.isAnimated() && (System.currentTimeMillis() / 800 & 1) == 1 ? 8 : 0;
        mc.getTextureManager().bindTexture(VERSION_CHECK_ICONS);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        UiDraw.enableAlphaBlend();
        Gui.drawModalRectWithCustomSizedTexture(x, y, status.getSheetOffset() * 8, v, 8, 8, 64, 16);
        UiDraw.disableAlphaBlend();
    }

    private static void drawGradient(int left, int top, int right, int bottom, int tl, int tr, int bl, int br) {
        if (left >= right || top >= bottom) {
            return;
        }
        GlStateManager.disableTexture2D();
        UiDraw.enableAlphaBlend();
        GlStateManager.disableAlpha();
        GlStateManager.shadeModel(GL11.GL_SMOOTH);
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        vertex(buf, right, top, tr);
        vertex(buf, left, top, tl);
        vertex(buf, left, bottom, bl);
        vertex(buf, right, bottom, br);
        tess.draw();
        GlStateManager.shadeModel(GL11.GL_FLAT);
        GlStateManager.enableAlpha();
        UiDraw.disableAlphaBlend();
        GlStateManager.enableTexture2D();
    }

    private static void vertex(BufferBuilder buf, int x, int y, int color) {
        buf.pos(x, y, 0.0D)
                .color((color >>> 16 & 255) / 255.0F, (color >>> 8 & 255) / 255.0F, (color & 255) / 255.0F,
                        (color >>> 24 & 255) / 255.0F)
                .endVertex();
    }

}
