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
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiListExtended;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * A scrolling list placed anywhere on a screen and clipped to its own bounds, with an optional selected entry.
 * <p>
 * It draws no background. Rows span the list minus its padding, and the scroll bar shows only when the rows don't fit.
 */
public class ScrollList<E extends GuiListExtended.IGuiListEntry> extends GuiListExtended {

    private static final int SCROLL_BAR_WIDTH = 6;
    // Vanilla leaves this much above the first row and below each one
    private static final int ROW_GAP = 4;

    private final List<E> entries = new ArrayList<>();

    private @Nullable E selected;
    private @Nullable String emptyKey;
    private boolean scrolling;
    private int paddingLeft;
    private int paddingRight;
    private int paddingBottom;
    private int scrollBarInset = SCROLL_BAR_WIDTH;
    private int scrollBarGutter = SCROLL_BAR_WIDTH + 2;

    public ScrollList(Minecraft mc, int left, int top, int width, int height, int slotHeight) {
        super(mc, width, height, top, top + height, slotHeight);
        this.setSlotXBoundsFromLeft(left);
    }

    public void setBounds(int left, int top, int width, int height) {
        this.setDimensions(width, height, top, top + height);
        this.setSlotXBoundsFromLeft(left);
    }

    /**
     * @param bottom extra room to scroll past the last row
     */
    public void setPadding(int left, int right, int bottom) {
        this.paddingLeft = left;
        this.paddingRight = right;
        this.paddingBottom = bottom;
    }

    /**
     * @param inset  how far the bar's left edge sits from the list's right edge
     * @param gutter the right padding while the bar shows
     */
    public void setScrollBar(int inset, int gutter) {
        this.scrollBarInset = inset;
        this.scrollBarGutter = gutter;
    }

    /**
     * @param key the translation key of the text an empty list shows, or null for none
     */
    public void setEmptyText(@Nullable String key) {
        this.emptyKey = key;
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        if (!this.visible) {
            return;
        }
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        this.bindAmountScrolled();

        UiDraw.scissor(this.left, this.top, this.width, this.bottom - this.top);
        GlStateManager.disableLighting();
        GlStateManager.disableFog();
        this.drawRows(mouseX, mouseY, partialTicks);
        GlStateManager.disableDepth();
        if (this.shouldShowScrollBar()) {
            this.drawScrollBar();
        }
        UiDraw.disableAlphaBlend();
        GL11.glDisable(GL11.GL_SCISSOR_TEST);

        if (this.entries.isEmpty() && this.emptyKey != null) {
            FontRenderer font = this.mc.fontRenderer;
            String text = I18n.format(this.emptyKey);
            font.drawStringWithShadow(text, this.left + (this.width - font.getStringWidth(text)) / 2.0F,
                    this.top + (this.bottom - this.top - font.FONT_HEIGHT) / 2.0F, 0xFF808080);
        }
    }

    @Override
    public void handleMouseInput() {
        if (!this.visible) {
            this.release();
            return;
        }
        if (!Mouse.isButtonDown(0) || !this.getEnabled()) {
            this.release();
        } else if (this.initialClickY == -1) {
            this.press(this.mouseX, this.mouseY);
        } else if (this.scrolling) {
            this.dragScrollBar(this.mouseY);
        }

        int wheel = Mouse.getEventDWheel();
        if (wheel != 0 && this.isMouseWithinList(this.mouseX, this.mouseY)) {
            this.setAmountScrolled(this.amountScrolled + (wheel > 0 ? -this.slotHeight : this.slotHeight) / 2.0F);
        }
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        int slot = this.visible ? this.slotAt(mouseX, mouseY) : -1;
        if (slot >= 0
                && this.getListEntry(slot)
                        .mousePressed(slot, mouseX, mouseY, button, mouseX - this.getListLeft(),
                                mouseY - this.getRowTop(slot))) {
            this.setEnabled(false);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        if (this.visible) {
            for (int slot = 0; slot < this.entries.size(); slot++) {
                this.getListEntry(slot)
                        .mouseReleased(slot, mouseX, mouseY, button, mouseX - this.getListLeft(),
                                mouseY - this.getRowTop(slot));
            }
        }
        this.setEnabled(true);
        return false;
    }

    /**
     * @return the row under a point, or {@code -1} for the padding, the scroll bar and anything outside
     */
    public int slotAt(int mouseX, int mouseY) {
        int offset = mouseY - this.getRowTop(0);
        if (offset < 0
                || !this.isMouseWithinList(mouseX, mouseY)
                || mouseX < this.getListLeft()
                || mouseX >= this.getListRight()
                || this.shouldShowScrollBar() && mouseX >= this.getScrollBarX()) {
            return -1;
        }
        int slot = offset / this.slotHeight;
        return slot < this.entries.size() ? slot : -1;
    }

    @Override
    public int getSlotIndexFromScreenCoords(int mouseX, int mouseY) {
        return this.slotAt(mouseX, mouseY);
    }

    public boolean isMouseWithinList(int mouseX, int mouseY) {
        return UiDraw.isMouseWithin(this.left, this.top, this.width, this.bottom - this.top, mouseX, mouseY);
    }

    public void setAmountScrolled(float scroll) {
        this.amountScrolled = MathHelper.clamp(scroll, 0.0F, this.getMaxScroll());
    }

    public void centerScrollOn(E entry) {
        int index = this.entries.indexOf(entry);
        if (index >= 0) {
            this.setAmountScrolled(index * this.slotHeight + (this.slotHeight - (this.bottom - this.top)) / 2.0F);
        }
    }

    public final List<E> children() {
        return this.entries;
    }

    @Override
    public E getListEntry(int slot) {
        return this.entries.get(slot);
    }

    /**
     * Replaces every entry and clears the selection. The scroll position stays where the new entries allow it.
     */
    public void replaceEntries(Collection<? extends E> entries) {
        this.entries.clear();
        this.entries.addAll(entries);
        this.selected = null;
        this.bindAmountScrolled();
        if (this.scrolling && !this.shouldShowScrollBar()) {
            this.scrolling = false;
            // The button is still down, so it must not count as a new click
            this.initialClickY = -2;
        }
    }

    public @Nullable E getSelected() {
        return this.selected;
    }

    public void setSelected(@Nullable E selected) {
        this.selected = selected;
    }

    @Override
    public int getMaxScroll() {
        if (this.entries.isEmpty()) {
            return 0;
        }
        return Math.max(0, this.getContentHeight() + ROW_GAP + this.paddingBottom - (this.bottom - this.top));
    }

    @Override
    public int getListWidth() {
        return Math.max(0, this.getListRight() - this.getListLeft());
    }

    public int getListLeft() {
        return this.left + this.paddingLeft;
    }

    public int getListRight() {
        return this.right - (this.shouldShowScrollBar() ? this.scrollBarGutter : this.paddingRight);
    }

    /**
     * @return the screen y of a row's top edge, wherever the list is scrolled to
     */
    public int getRowTop(int slot) {
        return this.top + ROW_GAP - this.getAmountScrolled() + this.headerPadding + slot * this.slotHeight;
    }

    @Override
    protected boolean isSelected(int slot) {
        return this.selected == this.entries.get(slot);
    }

    @Override
    protected int getSize() {
        return this.entries.size();
    }

    @Override
    protected int getScrollBarX() {
        return this.right - this.scrollBarInset;
    }

    /**
     * Handles the button going down, once per click. {@code initialClickY} is {@code -1} while the button is up, and
     * {@code -2} while it is held away from the scroll bar.
     */
    void press(int mouseX, int mouseY) {
        int slot = this.slotAt(mouseX, mouseY);
        if (slot >= 0) {
            long now = Minecraft.getSystemTime();
            this.elementClicked(slot, slot == this.selectedElement && now - this.lastClicked < 250L, mouseX, mouseY);
            this.selectedElement = slot;
            this.lastClicked = now;
        }
        int barLeft = this.getScrollBarX();
        this.scrolling = this.shouldShowScrollBar()
                && this.isMouseWithinList(mouseX, mouseY)
                && mouseX >= barLeft
                && mouseX < barLeft + SCROLL_BAR_WIDTH;
        this.initialClickY = this.scrolling ? mouseY : -2;
    }

    private void drawRows(int mouseX, int mouseY, float partialTicks) {
        int rowLeft = this.getListLeft();
        int rowHeight = this.slotHeight - ROW_GAP;
        for (int slot = 0; slot < this.entries.size(); slot++) {
            int rowTop = this.getRowTop(slot);
            if (rowTop + this.slotHeight < this.top || rowTop > this.bottom) {
                this.updateItemPos(slot, rowLeft, rowTop, partialTicks);
                continue;
            }
            this.drawSlot(slot, rowLeft, rowTop, rowHeight, mouseX, mouseY, partialTicks);
        }
    }

    private void drawScrollBar() {
        int thumbHeight = this.getThumbHeight();
        int thumbTop = this.top
                + (int) this.amountScrolled * (this.bottom - this.top - thumbHeight) / this.getMaxScroll();
        int barLeft = this.getScrollBarX();
        int barRight = barLeft + SCROLL_BAR_WIDTH;
        Gui.drawRect(barLeft, this.top, barRight, this.bottom, 0xFF000000);
        Gui.drawRect(barLeft, thumbTop, barRight, thumbTop + thumbHeight, 0xFF808080);
        Gui.drawRect(barLeft, thumbTop, barRight - 1, thumbTop + thumbHeight - 1, 0xFFC0C0C0);
    }

    private void release() {
        this.initialClickY = -1;
        this.scrolling = false;
    }

    private void dragScrollBar(int mouseY) {
        int track = this.bottom - this.top - this.getThumbHeight();
        if (mouseY < this.top) {
            this.setAmountScrolled(0.0F);
        } else if (mouseY > this.bottom) {
            this.setAmountScrolled(this.getMaxScroll());
        } else if (track > 0) {
            float perPixel = Math.max(1.0F, (float) this.getMaxScroll() / track);
            this.setAmountScrolled(this.amountScrolled + (mouseY - this.initialClickY) * perPixel);
        }
        this.initialClickY = mouseY;
    }

    private boolean shouldShowScrollBar() {
        return this.bottom > this.top && this.getMaxScroll() > 0;
    }

    private int getThumbHeight() {
        int viewHeight = this.bottom - this.top;
        int maxHeight = Math.max(1, viewHeight - 8);
        // `children()` lets a screen empty the list during a drag
        int contentHeight = Math.max(1, this.getContentHeight());
        return MathHelper.clamp(viewHeight * viewHeight / contentHeight, Math.min(32, maxHeight), maxHeight);
    }

    /**
     * An entry that only has to draw itself.
     */
    @FunctionalInterface
    public interface Entry extends IGuiListEntry {

        @Override
        default void updatePosition(int slot, int x, int y, float partialTicks) { }

        /**
         * @param relativeX the mouse's distance from the row's left edge
         * @param relativeY the mouse's distance from the row's top edge
         * @return whether the entry took the click
         */
        @Override
        default boolean mousePressed(int slot, int mouseX, int mouseY, int button, int relativeX, int relativeY) {
            return false;
        }

        @Override
        default void mouseReleased(int slot, int mouseX, int mouseY, int button, int relativeX, int relativeY) { }

    }

}
