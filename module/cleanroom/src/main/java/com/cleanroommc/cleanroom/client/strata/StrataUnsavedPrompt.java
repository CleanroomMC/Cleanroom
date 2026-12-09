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

import com.cleanroommc.cleanroom.client.strata.StrataButton.Style;
import com.cleanroommc.cleanroom.client.ui.UiButton;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import org.lwjgl.input.Keyboard;

/**
 * Asks what to do with unsaved layer edits before {@link StrataScreen} closes.
 */
final class StrataUnsavedPrompt extends GuiScreen {

    private static final int BUTTON_WIDTH = 100;
    private static final int GAP = 6;

    private final StrataScreen screen;

    StrataUnsavedPrompt(StrataScreen screen) {
        this.screen = screen;
    }

    @Override
    public void initGui() {
        int x = (this.width - BUTTON_WIDTH * 3 - GAP * 2) / 2;
        int y = this.height / 2 + 10;
        this.addButton(new StrataButton(x, y, BUTTON_WIDTH, 20, I18n.format("cleanroom.strata.unsaved.save"),
                        _ -> this.save())
                        .style(Style.PRIMARY)
                        .accent(StrataTheme.APPLY_GREEN));
        this.addButton(new StrataButton(x + BUTTON_WIDTH + GAP, y, BUTTON_WIDTH, 20,
                I18n.format("cleanroom.strata.unsaved.discard"), _ -> this.screen.leave()).style(Style.DANGER));
        this.addButton(new StrataButton(x + (BUTTON_WIDTH + GAP) * 2, y, BUTTON_WIDTH, 20, I18n.format("gui.cancel"),
                _ -> this.cancel()));
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        this.drawDefaultBackground();
        this.drawCenteredString(this.fontRenderer, I18n.format("cleanroom.strata.unsaved.title"), this.width / 2,
                this.height / 2 - 30, StrataTheme.TEXT_PRIMARY);
        this.drawCenteredString(this.fontRenderer, I18n.format("cleanroom.strata.unsaved.message"), this.width / 2,
                this.height / 2 - 14, StrataTheme.TEXT_MUTED);
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button instanceof UiButton uiButton) {
            uiButton.onClick();
        }
    }

    @Override
    protected void keyTyped(char typedChar, int key) {
        if (key == Keyboard.KEY_ESCAPE) {
            this.cancel();
        }
    }

    private void save() {
        if (this.screen.apply()) {
            this.screen.leave();
        } else {
            this.cancel();
        }
    }

    private void cancel() {
        this.mc.displayGuiScreen(this.screen);
    }

}
