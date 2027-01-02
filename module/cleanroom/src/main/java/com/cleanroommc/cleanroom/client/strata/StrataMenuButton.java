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
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.renderer.GlStateManager;

/**
 * Opens the Strata screen from the main, pause and options menus.
 */
public class StrataMenuButton extends GuiButton {

    public StrataMenuButton(int buttonId, int x, int y, int width, int height, String buttonText) {
        super(buttonId, x, y, width, height, buttonText);
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY, float partialTicks) {
        if (!this.visible) {
            return;
        }
        int right = this.x + this.width;
        int bottom = this.y + this.height;
        this.hovered = UiDraw.isMouseWithin(this.x, this.y, this.width, this.height, mouseX, mouseY);

        UiDraw.drawStoneBox(mc, this.x, this.y, this.width, this.height, this.getHoverState(this.hovered), this.zLevel);

        if (this.enabled) {
            // Animated hover sheen (clamped quads, no scissor conflict)
            if (this.hovered && this.width > 20) {
                float progress = (Minecraft.getSystemTime() % 2400L) / 2400.0F;
                int innerLeft = this.x + 2;
                int innerRight = right - 2;
                int center = innerLeft - 22 + (int) ((innerRight - innerLeft + 44) * progress);
                int sheenLeft = Math.max(innerLeft, center - 22);
                int sheenMid = Math.clamp(center, innerLeft, innerRight);
                int sheenRight = Math.min(innerRight, center + 22);
                if (sheenLeft < sheenMid) {
                    StrataTheme.drawHorizontalGradient(sheenLeft, this.y + 1, sheenMid, bottom - 1, 0x008AB9E8,
                            0x30A8D4FF);
                }
                if (sheenMid < sheenRight) {
                    StrataTheme.drawHorizontalGradient(sheenMid, this.y + 1, sheenRight, bottom - 1, 0x30A8D4FF,
                            0x008AB9E8);
                }
            }

            int edgeColor = StrataTheme.withAlpha(StrataTheme.ACCENT_STRATA, this.hovered ? 0x36 : 0x1A);
            int edgeWidth = Math.min(20, this.width / 3);
            StrataTheme.drawHorizontalGradient(this.x + 1, this.y + 1, this.x + edgeWidth, bottom - 1, edgeColor,
                    0x008AB9E8);
            StrataTheme.drawHorizontalGradient(right - edgeWidth, this.y + 1, right - 1, bottom - 1, 0x008AB9E8,
                    edgeColor);
            drawRect(this.x + 1, this.y + 1, right - 1, this.y + 2, this.hovered ? 0x44A8D4FF : 0x26A8D4FF);
            StrataTheme.drawBorder(this.x + 1, this.y + 1, right - 1, bottom - 1, StrataTheme.withAlpha(
                            StrataTheme.ACCENT_STRATA, this.hovered ? 190 : 75));
        }

        // Centered emblem + normal-weight label, keeping right 16px clear for NotificationModUpdateScreen badge
        FontRenderer font = mc.fontRenderer;
        String label = this.displayString;
        int availLeft = this.x + 6;
        int availRight = right - 16;
        int availWidth = Math.max(0, availRight - availLeft);
        int totalWidth = 15 + font.getStringWidth(label);
        int contentX;
        if (totalWidth <= availWidth) {
            contentX = Math.clamp(this.x + (this.width - totalWidth) / 2, availLeft, availRight - totalWidth);
        } else {
            contentX = availLeft;
            label = font.trimStringToWidth(label, Math.max(0, availWidth - 15));
        }

        StrataTheme.drawStrataEmblem(contentX, this.y + (this.height - 10) / 2, 10, this.hovered && this.enabled);
        int textColor = !this.enabled ? 0xA0A0A0 : (this.hovered ? 0xFFFFA0 : 0xE0E0E0);
        this.drawString(font, label, contentX + 15, this.y + (this.height - font.FONT_HEIGHT) / 2 + 1, textColor);

        this.mouseDragged(mc, mouseX, mouseY);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

}
