/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.client.controls;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiTextField;

public class GuiClearableTextField extends GuiTextField {

    public GuiClearableTextField(
        int componentId, FontRenderer fontrendererObj, int x, int y, int par5Width, int par6Height) {
        super(componentId, fontrendererObj, x, y, par5Width, par6Height);
    }

    /** Called when mouse is clicked, regardless as to whether it is over this button or not. */
    public boolean mouseClicked(int mouseX, int mouseY, int mouseButton) {
        boolean flag = mouseX >= this.x &&
            mouseX < this.x + this.width &&
            mouseY >= this.y &&
            mouseY < this.y + this.height;
        if (this.getCanLoseFocus()) {
            this.setFocused(flag);
        }

        if (this.isFocused() && flag) {
            if (mouseButton == 0) {
                int i = mouseX - this.x;
                if (this.getEnableBackgroundDrawing()) {
                    i -= 4;
                }

                String s = this.fontRenderer.trimStringToWidth(
                    this.getText().substring(this.lineScrollOffset), this.getWidth()
                );
                this.setCursorPosition(this.fontRenderer.trimStringToWidth(s, i).length() + this.lineScrollOffset);
                return true;
            } else if (mouseButton == 1 && !getText().isEmpty()) {
                setText("");
                this.setCursorPositionZero();
                return true;
            }
        }

        return false;
    }

}
