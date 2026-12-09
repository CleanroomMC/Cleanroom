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

import com.cleanroommc.cleanroom.client.ui.UiButton;
import com.cleanroommc.cleanroom.client.ui.UiDraw;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.text.TextFormatting;

import java.util.function.Consumer;

/**
 * A button used on the {@link StrataScreen}.
 */
class StrataButton extends UiButton {

    private Style style = Style.SECONDARY;
    private int accentColor = StrataTheme.ACCENT_STRATA;
    private boolean active;
    private @Nullable String badge;
    private int iconU = -1;
    private int iconV = -1;
    private @Nullable Glyph glyph;

    StrataButton(int x, int y, int width, int height, String text, @Nullable Consumer<UiButton> onPress) {
        super(x, y, width, height, text, onPress);
    }

    public StrataButton style(Style style) {
        this.style = style;
        return this;
    }

    public StrataButton accent(int accentColor) {
        this.accentColor = accentColor;
        return this;
    }

    public StrataButton active(boolean active) {
        this.active = active;
        return this;
    }

    public StrataButton badge(@Nullable String badge) {
        this.badge = badge;
        return this;
    }

    public StrataButton spriteIcon(int u, int v) {
        this.iconU = u;
        this.iconV = v;
        this.glyph = null;
        return this;
    }

    public StrataButton glyphIcon(Glyph glyph) {
        this.glyph = glyph;
        this.iconU = -1;
        this.iconV = -1;
        return this;
    }

    @Override
    protected void renderBackground(Minecraft mc) {
        int left = this.x;
        int top = this.y;
        int right = this.x + this.width;
        int bottom = this.y + this.height;

        if (this.style == Style.TAB) {
            if (this.active) {
                drawRect(left, top, right, bottom, StrataTheme.withAlpha(this.accentColor, 34));
                drawRect(left, bottom - 2, right, bottom, this.accentColor);
            } else if (this.hovered && this.enabled) {
                drawRect(left, top, right, bottom, 0x22FFFFFF);
                drawRect(left, bottom - 1, right, bottom, StrataTheme.withAlpha(this.accentColor, 150));
            }
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            return;
        }

        super.renderBackground(mc);

        if (this.enabled && (this.style == Style.PRIMARY || this.style == Style.DANGER)) {
            boolean danger = this.style == Style.DANGER;
            int tint = danger ? StrataTheme.DANGER : this.accentColor;
            drawRect(left + 1, top + 1, right - 1, bottom - 1, StrataTheme.withAlpha(tint,
                            this.hovered ? 64 : (danger ? 38 : 42)));
            StrataTheme.drawBorder(left + 1, top + 1, right - 1, bottom - 1, StrataTheme.withAlpha(tint,
                            this.hovered ? 225 : (danger ? 155 : 165)));
        }
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    protected void renderContents(Minecraft mc) {
        FontRenderer font = mc.fontRenderer;
        int color = this.textColor();
        boolean hasSprite = this.iconU >= 0 && this.iconV >= 0;
        boolean hasGlyph = this.glyph != null;
        boolean hasIcon = hasSprite || hasGlyph;

        if (this.style == Style.TAB) {
            String label = this.active ? TextFormatting.BOLD + this.displayString : this.displayString;
            int labelW = font.getStringWidth(label);
            boolean showBadge = this.badge != null && !this.badge.isEmpty();
            int badgeW = showBadge ? StrataTheme.pillWidth(font, this.badge) + 4 : 0;
            int totalW = labelW + badgeW;
            if (showBadge && totalW <= this.width - 8) {
                int startX = this.x + (this.width - totalW) / 2;
                int textY = this.y + (this.height - font.FONT_HEIGHT) / 2;
                font.drawStringWithShadow(label, startX, textY, color);
                int pillLeft = startX + labelW + 4;
                int pillTop = this.y + (this.height - StrataTheme.PILL_HEIGHT) / 2;
                if (this.active) {
                    StrataTheme.drawAccentPill(font, this.badge, pillLeft, pillTop, this.accentColor);
                } else {
                    StrataTheme.drawPill(font, this.badge, pillLeft, pillTop, StrataTheme.SURFACE_INSET,
                            StrataTheme.BORDER_SUBTLE, StrataTheme.TEXT_MUTED);
                }
            } else {
                UiDraw.drawScrollingString(font, label, this.x + 4, this.y, this.x + this.width - 4,
                        this.y + this.height - 1, color);
            }
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            return;
        }

        if (!hasIcon) {
            UiDraw.drawScrollingString(font, this.displayString, this.x + 4, this.y, this.x + this.width - 4,
                    this.y + this.height, color);
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            return;
        }

        int iconSize = hasSprite ? 10 : 8;
        boolean showText = !this.displayString.isEmpty() && this.width >= iconSize + 18;
        int textW = showText ? font.getStringWidth(this.displayString) : 0;
        int gap = showText ? 4 : 0;
        int contentW = iconSize + gap + textW;
        int startX = Math.max(this.x + 3, this.x + (this.width - contentW) / 2);
        int centerY = this.y + this.height / 2;

        if (hasSprite) {
            mc.getTextureManager().bindTexture(StrataTheme.ICONS);
            float brightness = this.enabled ? 1.0F : 0.45F;
            GlStateManager.color(brightness, brightness, brightness, 1.0F);
            UiDraw.enableAlphaBlend();
            drawModalRectWithCustomSizedTexture(startX, centerY - 5, this.iconU, this.iconV, 10, 10, 64, 64);
            UiDraw.disableAlphaBlend();
        } else {
            this.glyph.draw(startX + 4, centerY, StrataTheme.opaque(color));
        }

        if (showText) {
            int textLeft = startX + iconSize + gap;
            int textRight = this.x + this.width - 3;
            if (textRight > textLeft) {
                UiDraw.drawScrollingString(font, this.displayString, textLeft, this.y, textRight, this.y + this.height,
                        color);
            }
        }
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    protected int textColor() {
        if (this.packedFGColour != 0) {
            return StrataTheme.opaque(this.packedFGColour);
        }
        if (!this.enabled) {
            return 0xFFA0A0A0;
        }
        if (this.style == Style.TAB) {
            return this.active
                    ? StrataTheme.TEXT_PRIMARY
                    : (this.hovered ? StrataTheme.TEXT_SECONDARY : StrataTheme.TEXT_MUTED);
        }
        if (this.style == Style.DANGER && this.hovered) {
            return StrataTheme.DANGER;
        }
        return this.hovered ? 0xFFFFFFA0 : 0xFFE0E0E0;
    }

    enum Style {

        SECONDARY,
        PRIMARY,
        DANGER,
        TAB

    }

    enum Glyph {

        UP("", "   #", "  ###", " #  #", "#    #"),
        DOWN("", "#    #", " #  #", "  ###", "   #"),
        PLUS("   #", "   #", "   #", "#######", "   #", "   #", "   #"),
        CLOSE("", " #   #", "  # #", "   #", "  # #", " #   #"),
        LOCK(" ####", " #  #", " #  #", "######", "######", "######", "######"),
        STAR("   #", "  ###", "#######", "#######", " #####", " # # #"),
        STAR_OUTLINE("   #", "   #", "##   ##", " #   #", " #####", " #   #");

        private final String[] rows;

        Glyph(String... rows) {
            this.rows = rows;
        }

        /**
         * The center is the fourth pixel of the fourth row.
         */
        void draw(int centerX, int centerY, int color) {
            int left = centerX - 3;
            int top = centerY - 3;
            for (String row : this.rows) {
                int end;
                for (int start = row.indexOf('#'); start >= 0; start = row.indexOf('#', end)) {
                    end = row.indexOf(' ', start);
                    end = end < 0 ? row.length() : end;
                    drawRect(left + start, top, left + end, top + 1, color);
                }
                top++;
            }
        }

    }

}
