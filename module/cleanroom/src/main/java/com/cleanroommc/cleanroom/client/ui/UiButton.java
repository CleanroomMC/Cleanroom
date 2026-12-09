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

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;

import java.util.function.Consumer;

/**
 * A stone button that runs a callback. Its screen forwards {@code actionPerformed} to {@link #onClick()}.
 */
public class UiButton extends GuiButton {

    private final @Nullable Consumer<UiButton> onPress;

    public UiButton(int x, int y, int width, int height, String text, @Nullable Consumer<UiButton> onPress) {
        super(-1, x, y, width, height, text);
        this.onPress = onPress;
    }

    public void onClick() {
        if (this.onPress != null) {
            this.onPress.accept(this);
        }
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY, float partialTicks) {
        if (!this.visible) {
            return;
        }
        this.hovered = UiDraw.isMouseWithin(this.x, this.y, this.width, this.height, mouseX, mouseY);
        this.renderBackground(mc);
        this.mouseDragged(mc, mouseX, mouseY);
        this.renderContents(mc);
    }

    protected void renderBackground(Minecraft mc) {
        UiDraw.drawStoneBox(mc, this.x, this.y, this.width, this.height, this.getHoverState(this.hovered), this.zLevel);
    }

    protected void renderContents(Minecraft mc) {
        UiDraw.drawScrollingString(mc.fontRenderer, this.displayString, this.x + 2, this.y, this.x + this.width - 2,
                this.y + this.height, this.textColor());
    }

    protected int textColor() {
        if (this.packedFGColour != 0) {
            return this.packedFGColour;
        }
        if (!this.enabled) {
            return 0xA0A0A0;
        }
        return this.hovered ? 0xFFFFA0 : 0xE0E0E0;
    }

}
