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

import org.apache.commons.lang3.mutable.MutableBoolean;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.init.SoundEvents;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.MathHelper;
import net.minecraftforge.fml.client.config.GuiUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public final class DropdownMenu extends Gui {

    private static final int BORDER = 1;
    private static final int SPACING = 1;

    private final DropdownMenuHandler handler;
    private final List<MenuItem> items = new ArrayList<>();

    private Alignment alignment = Alignment.BELOW_LEFT;
    private @Nullable DropdownMenu parent;
    private @Nullable DropdownMenu subMenu;

    private boolean visible;

    private int x;
    private int y;
    private int width;
    private int height;

    private DropdownMenu(DropdownMenuHandler handler) {
        this.handler = handler;
        this.visible = false;
    }

    public static Builder builder(DropdownMenuHandler handler) {
        return new Builder(handler);
    }

    public void toggle(int mouseX, int mouseY) {
        this.toggle(new Anchor(mouseX, mouseY, 0, 0));
    }

    public void toggle(GuiButton widget) {
        this.toggle(new Anchor(widget.x, widget.y, widget.width, widget.height));
    }

    private void toggle(Anchor anchor) {
        if (!this.visible) {
            this.show(anchor);
        } else {
            this.hide();
        }
    }

    public void hide() {
        this.items.forEach(child -> {
            child.visible = false;
            if (child instanceof DropdownItem menu) {
                menu.subMenu.hide();
            }
        });
        this.subMenu = null;
        this.visible = false;
    }

    public void drawScreen(Minecraft minecraft, int mouseX, int mouseY) {
        drawRect(this.x, this.y, this.x + this.width, this.y + this.height, 0xAA000000);
        this.items.forEach(widget -> widget.drawWidget(minecraft, mouseX, mouseY));
        if (this.subMenu != null) {
            this.subMenu.drawScreen(minecraft, mouseX, mouseY);
        }
    }

    public boolean mousePressed(Minecraft mc, int mouseX, int mouseY) {
        if (!this.visible) {
            return false;
        }

        for (MenuItem item : this.items) {
            if (item.mousePressed(mouseX, mouseY)) {
                mc.getSoundHandler()
                        .playSound(PositionedSoundRecord.getMasterRecord(SoundEvents.UI_BUTTON_CLICK, 1.0F));
                item.onClick();
                return true;
            }
        }
        return this.subMenu != null && this.subMenu.mousePressed(mc, mouseX, mouseY);
    }

    private void setAlignment(Alignment alignment) {
        this.alignment = alignment;
    }

    private void show(Anchor anchor) {
        this.updatePosition(anchor);
        this.items.forEach(child -> child.visible = true);
        this.visible = true;
        if (this.parent == null) {
            this.handler.setMenu(this);
        }
    }

    private void hideSubMenu() {
        if (this.subMenu != null) {
            this.subMenu.hide();
            this.subMenu = null;
        }
    }

    private void updatePosition(Anchor anchor) {
        ScaledResolution resolution = new ScaledResolution(Minecraft.getMinecraft());
        int contentWidth = this.items.stream().mapToInt(item -> item.width).max().orElse(0);
        int contentHeight = this.items.stream().mapToInt(item -> item.height).sum() + Math.max(0, this.items.size() - 1)
                        * SPACING;
        this.width = Math.min(contentWidth + BORDER * 2, resolution.getScaledWidth());
        this.height = contentHeight + BORDER * 2;
        this.alignment.aligner.accept(this, anchor);
        this.x = MathHelper.clamp(this.x, 0, Math.max(0, resolution.getScaledWidth() - this.width));
        this.y = MathHelper.clamp(this.y, 0, Math.max(0, resolution.getScaledHeight() - this.height));
        this.layoutItems();
    }

    private void layoutItems() {
        int itemY = this.y + BORDER;
        for (MenuItem item : this.items) {
            item.x = this.x + BORDER;
            item.y = itemY;
            item.width = this.width - BORDER * 2;
            itemY += item.height + SPACING;
        }
    }

    private void addItem(MenuItem item) {
        this.items.add(item);
        item.visible = false;
    }

    private void deepClose() {
        this.handler.setMenu(null);
    }

    public enum Alignment {

        BELOW_LEFT((menu, rectangle) -> {
            menu.x = rectangle.left() - 1;
            menu.y = rectangle.bottom();
        }),
        BELOW_RIGHT((menu, rectangle) -> {
            menu.x = rectangle.right() - menu.width + 1;
            menu.y = rectangle.bottom();
        }),
        END_TOP((menu, rectangle) -> {
            menu.x = rectangle.right();
            menu.y = rectangle.top() - 1;
        });

        private final MenuAligner aligner;

        Alignment(MenuAligner positioner) {
            this.aligner = positioner;
        }

    }

    private interface MenuAligner {

        void accept(DropdownMenu menu, Anchor anchor);

    }

    private static class MenuItem extends Gui {

        private static final ResourceLocation TEXTURE = new ResourceLocation("cleanroom", "textures/gui/dropdown.png");

        protected final DropdownMenu parent;
        private final String label;
        private final @Nullable Runnable onClick;

        protected int width;
        protected int height;
        protected int x;
        protected int y;
        protected boolean hovered;
        private boolean visible;

        private MenuItem(DropdownMenu menu, String label, @Nullable Runnable onClick) {
            this.label = label;
            this.parent = menu;
            this.onClick = onClick;
        }

        protected boolean selected() {
            return false;
        }

        /**
         * Override to draw additional content at the item's right edge.
         */
        protected void drawExtra(Minecraft minecraft, FontRenderer font) { }

        /**
         * @return the room {@link #drawExtra} needs
         */
        protected int extraWidth(FontRenderer font) {
            return 0;
        }

        protected void onClick() {
            if (this.onClick != null) {
                this.onClick.run();
            }
            this.parent.deepClose();
        }

        protected final int labelOffset(FontRenderer font) {
            return (this.height - font.FONT_HEIGHT) / 2 + 1;
        }

        private void drawWidget(Minecraft minecraft, int mouseX, int mouseY) {
            if (!this.visible) {
                return;
            }
            this.hovered = UiDraw.isMouseWithin(this.x, this.y, this.width, this.height, mouseX, mouseY);

            minecraft.getTextureManager().bindTexture(TEXTURE);
            GuiUtils.drawContinuousTexturedBox(this.x, this.y, this.hovered || this.selected() ? 12 : 0, 0, this.width,
                    this.height, 12, 12, 2, this.zLevel);

            FontRenderer font = minecraft.fontRenderer;
            int offset = this.labelOffset(font);
            String text = font.trimStringToWidth(this.label, Math.max(0,
                            this.width - offset * 2 - this.extraWidth(font)));
            this.drawString(font, text, this.x + offset, this.y + offset, 0xFFFFFFFF);
            this.drawExtra(minecraft, font);
        }

        private int calculateWidth() {
            FontRenderer font = Minecraft.getMinecraft().fontRenderer;
            return this.labelOffset(font) * 2 + font.getStringWidth(this.label) + this.extraWidth(font);
        }

        private boolean mousePressed(int mouseX, int mouseY) {
            return this.visible && UiDraw.isMouseWithin(this.x, this.y, this.width, this.height, mouseX, mouseY);
        }

    }

    private static final class CheckboxMenuItem extends MenuItem {

        private static final ResourceLocation TEXTURE = new ResourceLocation("cleanroom", "textures/gui/checkbox.png");
        private static final int SIZE = 14;

        private final MutableBoolean holder;
        private final Function<Boolean, Boolean> callback;

        /**
         * @param callback {@code true} will close the menu.
         */
        private CheckboxMenuItem(DropdownMenu menu, String label, MutableBoolean holder,
                Function<Boolean, Boolean> callback) {
            super(menu, label, null);
            this.holder = holder;
            this.callback = callback;
        }

        @Override
        protected void drawExtra(Minecraft minecraft, FontRenderer font) {
            int offset = (this.height - SIZE) / 2;
            minecraft.getTextureManager().bindTexture(TEXTURE);
            UiDraw.enableAlphaBlend();
            drawModalRectWithCustomSizedTexture(this.x + this.width - SIZE - offset, this.y + offset,
                    this.hovered ? SIZE : 0, this.holder.booleanValue() ? SIZE : 0, SIZE, SIZE, 64, 64);
            UiDraw.disableAlphaBlend();
        }

        @Override
        protected int extraWidth(FontRenderer font) {
            return SIZE + (this.height - SIZE) / 2;
        }

        @Override
        protected void onClick() {
            boolean newValue = !this.holder.booleanValue();
            this.holder.setValue(newValue);
            if (this.callback.apply(newValue)) {
                this.parent.deepClose();
            } else {
                this.parent.hideSubMenu();
            }
        }

    }

    private static final class DropdownItem extends MenuItem {

        private final DropdownMenu subMenu;

        private DropdownItem(DropdownMenu menu, DropdownMenu subMenu, String label) {
            super(menu, label, null);
            this.subMenu = subMenu;
        }

        @Override
        protected void drawExtra(Minecraft minecraft, FontRenderer font) {
            this.drawString(font, ">", this.x + this.width - 10, this.y + this.labelOffset(font), 0xFFFFFFFF);
        }

        @Override
        protected int extraWidth(FontRenderer font) {
            return font.getStringWidth(">") + this.labelOffset(font);
        }

        @Override
        protected void onClick() {
            if (this.selected()) {
                this.parent.hideSubMenu();
                return;
            }

            this.parent.hideSubMenu();
            this.parent.subMenu = this.subMenu;
            this.subMenu.show(new Anchor(this.x, this.y, this.width, this.height));
        }

        @Override
        protected boolean selected() {
            return this.parent.subMenu == this.subMenu;
        }

    }

    private record Anchor(int left, int top, int width, int height) {

        private int right() {
            return this.left + this.width;
        }

        private int bottom() {
            return this.top + this.height;
        }

    }

    public static final class Builder {

        private final DropdownMenu base;
        private final List<MenuItem> items = new ArrayList<>();

        private int minItemWidth = 0;
        private int minItemHeight = 20;

        private Builder(DropdownMenuHandler handler) {
            this.base = new DropdownMenu(handler);
        }

        public Builder setMinItemSize(int width, int height) {
            this.minItemWidth = width;
            this.minItemHeight = height;
            return this;
        }

        public Builder setAlignment(Alignment alignment) {
            this.base.setAlignment(alignment);
            return this;
        }

        public Builder addItem(String label, Runnable onClick) {
            this.items.add(new MenuItem(this.base, label, onClick));
            return this;
        }

        public Builder addCheckbox(String label, MutableBoolean holder, Function<Boolean, Boolean> callback) {
            this.items.add(new CheckboxMenuItem(this.base, label, holder, callback));
            return this;
        }

        public Builder addMenu(String label, Builder builder) {
            DropdownMenu menu = builder.build();
            menu.parent = this.base;
            this.items.add(new DropdownItem(this.base, menu, label));
            return this;
        }

        public DropdownMenu build() {
            this.items.forEach(item -> item.height = this.minItemHeight);
            int width = Math.max(this.minItemWidth,
                    this.items.stream().mapToInt(MenuItem::calculateWidth).max().orElse(0));
            this.items.forEach(item -> {
                item.width = width;
                this.base.addItem(item);
            });
            return this.base;
        }

    }

}
