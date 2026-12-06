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

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiControls;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.init.SoundEvents;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.client.settings.KeyModifier;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

public class GuiKeyboardLayout extends Gui {

    @FunctionalInterface
    public interface KeyClickListener {

        void onKeyClicked(int keyCode, int modifiersMask);

    }

    private static final float TOTAL_UNITS_X = 22.90F;
    private static final float TOTAL_UNITS_Y = 6.35F;

    private static final ResourceLocation WIDGETS_TEX = new ResourceLocation("textures/gui/widgets.png");
    private static final int BTN_TEX_X = 0;
    private static final int BTN_TEX_Y = 66;
    private static final int BTN_TEX_W = 200;
    private static final int BTN_TEX_H = 20;

    private static final int BG_CONTAINER = 0xAA0D0E12;
    private static final int KEY_FREE_TINT = 0xFF6EE08B;
    private static final int KEY_FREE_TEXT = 0xFFD8FFE2;

    private static final int KEY_USED_TINT = 0xFF70ACFF;
    private static final int KEY_USED_TEXT = 0xFFFFFFFF;

    private static final int KEY_CONFLICT_TINT = 0xFFFF6E6E;
    private static final int KEY_CONFLICT_TEXT = 0xFFFFDCDC;

    private static final int TAB_IDLE_TINT = 0xFFB8BCC6;
    private static final int TAB_HOVER_TINT = 0xFFE0E6F5;
    private static final int TAB_SELECTED_TINT = 0xFF78B4FF;

    private static final int KEY_HOVER_BORDER = 0xFFFFFFFF;
    private static final int KEY_MOD_HIGHLIGHT = 0xFFE6C25A;

    private static final int TAB_HEIGHT = 14;
    private static final int LEGEND_SWATCH_SIZE = 8;
    private static final int[] LEGEND_TINTS = {
        KEY_CONFLICT_TINT,
        KEY_USED_TINT,
        KEY_FREE_TINT
    };

    private static final KeyModifier[] MODIFIER_BUTTONS = {
        KeyModifier.NONE,
        KeyModifier.CONTROL,
        KeyModifier.SHIFT,
        KeyModifier.ALT
    };

    private static final List<KeyCap> LAYOUT = buildAnsiLayout();

    private final GuiScreen parent;
    private final Minecraft mc;

    private int left;
    private int top;
    private int right;
    private int bottom;

    private float unitSize;
    private float originX;
    private float originY;

    private final int[] keyX1 = new int[LAYOUT.size()];
    private final int[] keyY1 = new int[LAYOUT.size()];
    private final int[] keyX2 = new int[LAYOUT.size()];
    private final int[] keyY2 = new int[LAYOUT.size()];
    private final int[] keyLabelW = new int[LAYOUT.size()];
    private final float[] keyLabelScale = new float[LAYOUT.size()];

    private final int[] tabX = new int[MODIFIER_BUTTONS.length];
    private final int[] tabW = new int[MODIFIER_BUTTONS.length];
    private int tabY;

    private final String[] legendLabels = new String[LEGEND_TINTS.length];
    private final int[] legendTextX = new int[LEGEND_TINTS.length];
    private final int[] legendSwatchX = new int[LEGEND_TINTS.length];
    private int legendY;

    private int activeModifiersMask = KeyModifier.MASK_NONE;

    @SuppressWarnings("unchecked")
    private final List<KeyBinding>[] activeBindings = new List[256];
    private final int[] otherModifierCounts = new int[256];
    private final boolean[] conflictingKeys = new boolean[256];
    private final String[] countLabels = new String[256];
    private final Map<KeyBinding, List<KeyBinding>> bindingConflicts = new IdentityHashMap<>();

    private int lastBindingsHash = 0;

    @Nullable private KeyClickListener onKeyClicked;

    public GuiKeyboardLayout(GuiControls parent, Minecraft mc) {
        this(parent, mc, 0, 63, parent.width, parent.height - 72);
    }

    public GuiKeyboardLayout(GuiScreen parent, Minecraft mc, int left, int top, int right, int bottom) {
        this.parent = parent;
        this.mc = mc;
        setBounds(left, top, right, bottom);
        refreshBindings();
    }

    public void setBounds(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
        recomputeLayoutMetrics();
    }

    public void setOnKeyClicked(@Nullable KeyClickListener onKeyClicked) {
        this.onKeyClicked = onKeyClicked;
    }

    public int getActiveModifiersMask() {
        return activeModifiersMask;
    }

    public void setActiveModifiersMask(int mask) {
        this.activeModifiersMask = mask;
        refreshBindings();
    }

    public void toggleModifier(KeyModifier modifier) {
        if (modifier == null || modifier == KeyModifier.NONE) {
            setActiveModifiersMask(KeyModifier.MASK_NONE);
        } else {
            setActiveModifiersMask(this.activeModifiersMask ^ KeyModifier.toMask(modifier));
        }
    }

    public void refreshBindings() {
        Arrays.fill(activeBindings, null);
        Arrays.fill(otherModifierCounts, 0);
        Arrays.fill(conflictingKeys, false);
        Arrays.fill(countLabels, null);
        bindingConflicts.clear();

        KeyBinding[] allBindings = mc.gameSettings.keyBindings;
        for (KeyBinding kb : allBindings) {
            int code = kb.getKeyCode();
            if (code <= 0 || code >= 256) {
                continue;
            }

            int kbMask = kb.getKeyModifiersMask();
            if (kbMask == activeModifiersMask && kbMask == KeyModifier.filterMask(activeModifiersMask, code)) {
                List<KeyBinding> list = activeBindings[code];
                if (list == null) {
                    activeBindings[code] = list = new ArrayList<>(2);
                }
                list.add(kb);
            } else {
                otherModifierCounts[code]++;
            }
        }

        for (int keyCode = 1; keyCode < 256; keyCode++) {
            List<KeyBinding> list = activeBindings[keyCode];
            if (list == null) {
                continue;
            }
            if (list.size() > 1) {
                countLabels[keyCode] = String.valueOf(list.size());
            }
            for (KeyBinding kb : list) {
                for (KeyBinding other : allBindings) {
                    if (other == kb || other.getKeyCode() == 0) {
                        continue;
                    }
                    if (kb.conflicts(other)) {
                        conflictingKeys[keyCode] = true;
                        bindingConflicts.computeIfAbsent(kb, k -> new ArrayList<>(2)).add(other);
                    }
                }
            }
        }

        lastBindingsHash = computeBindingsHash();
    }

    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        if (computeBindingsHash() != lastBindingsHash) {
            refreshBindings();
        }

        drawRect(left, top, right, bottom, BG_CONTAINER);
        drawHorizontalLine(left, right - 1, top, 0xFF000000);
        drawHorizontalLine(left, right - 1, bottom - 1, 0xFF000000);

        int hoveredTab = findHoveredTab(mouseX, mouseY);
        int hoveredKey = (hoveredTab == -1) ? findHoveredKey(mouseX, mouseY) : -1;

        BufferBuilder buf = beginButtons();
        for (int i = 0; i < MODIFIER_BUTTONS.length; i++) {
            boolean selected = isModifierButtonActive(MODIFIER_BUTTONS[i]);
            int tint = selected ? TAB_SELECTED_TINT : (i == hoveredTab ? TAB_HOVER_TINT : TAB_IDLE_TINT);
            emitButtonQuads(buf, tabX[i], tabY, tabX[i] + tabW[i], tabY + TAB_HEIGHT, tint);
        }
        for (int i = 0; i < LEGEND_TINTS.length; i++) {
            emitButtonQuads(
                buf, legendSwatchX[i], legendY,
                legendSwatchX[i] + LEGEND_SWATCH_SIZE, legendY + LEGEND_SWATCH_SIZE, LEGEND_TINTS[i]
            );
        }
        for (int i = 0; i < LAYOUT.size(); i++) {
            int code = LAYOUT.get(i).keyCode();
            int tint = conflictingKeys[code]
                ? KEY_CONFLICT_TINT
                : (activeBindings[code] != null ? KEY_USED_TINT : KEY_FREE_TINT);
            if (i == hoveredKey) {
                tint = brighten(tint, 40);
            }
            emitButtonQuads(buf, keyX1[i], keyY1[i], keyX2[i], keyY2[i], tint);
        }
        endButtons();

        drawTopBarForeground(hoveredTab);
        for (int i = 0; i < LAYOUT.size(); i++) {
            drawKeyCapForeground(i, i == hoveredKey);
        }

        if (hoveredKey != -1) {
            drawKeyTooltip(LAYOUT.get(hoveredKey), mouseX, mouseY);
        }
    }

    public boolean mouseClicked(int mouseX, int mouseY, int mouseButton) {
        if (mouseButton != 0 || !isInside(mouseX, mouseY, left, top, right, bottom)) {
            return false;
        }

        int clickedTab = findHoveredTab(mouseX, mouseY);
        if (clickedTab != -1) {
            playClickSound();
            toggleModifier(MODIFIER_BUTTONS[clickedTab]);
            return true;
        }

        int clickedKey = findHoveredKey(mouseX, mouseY);
        if (clickedKey != -1) {
            KeyCap key = LAYOUT.get(clickedKey);
            playClickSound();
            int filteredMask = KeyModifier.filterMask(activeModifiersMask, key.keyCode());

            if (onKeyClicked != null) {
                onKeyClicked.onKeyClicked(key.keyCode(), filteredMask);
            }
            return true;
        }

        return false;
    }

    private void drawTopBarForeground(int hoveredTab) {
        FontRenderer font = mc.fontRenderer;
        for (int i = 0; i < MODIFIER_BUTTONS.length; i++) {
            boolean selected = isModifierButtonActive(MODIFIER_BUTTONS[i]);
            int accent = (i == hoveredTab) ? KEY_HOVER_BORDER : (selected ? 0xFFAAD4FF : 0);
            if (accent != 0) {
                drawBorder(tabX[i], tabY, tabX[i] + tabW[i], tabY + TAB_HEIGHT, accent);
            }
            drawCenteredString(
                font, getModifierLabel(MODIFIER_BUTTONS[i]), tabX[i] + tabW[i] / 2, tabY + 3,
                selected ? 0xFFFFFFFF : 0xFFE0E0E0
            );
        }

        for (int i = 0; i < legendLabels.length; i++) {
            font.drawStringWithShadow(legendLabels[i], legendTextX[i], legendY, 0xFFCCCCCC);
        }
    }

    private void drawKeyCapForeground(int index, boolean hovered) {
        KeyCap key = LAYOUT.get(index);
        int code = key.keyCode();
        int x1 = keyX1[index];
        int y1 = keyY1[index];
        int x2 = keyX2[index];
        int y2 = keyY2[index];

        boolean isConflict = conflictingKeys[code];
        boolean isUsed = activeBindings[code] != null;
        int textColor = isConflict ? KEY_CONFLICT_TEXT : (isUsed ? KEY_USED_TEXT : KEY_FREE_TEXT);

        if (hovered) {
            drawBorder(x1, y1, x2, y2, KEY_HOVER_BORDER);
        } else if (isKeyInActiveModifiers(code)) {
            drawBorder(x1, y1, x2, y2, KEY_MOD_HIGHLIGHT);
        }

        if (otherModifierCounts[code] > 0) {
            drawRect(x2 - 4, y1 + 2, x2 - 2, y1 + 4, KEY_MOD_HIGHLIGHT);
        }

        float scale = keyLabelScale[index];
        if (scale > 0.0F) {
            FontRenderer font = mc.fontRenderer;
            GlStateManager.pushMatrix();
            GlStateManager.translate((x1 + x2) * 0.5F, (y1 + y2) * 0.5F, 0.0F);
            GlStateManager.scale(scale, scale, 1.0F);
            font.drawStringWithShadow(key.label(), -keyLabelW[index] * 0.5F, -font.FONT_HEIGHT * 0.5F + 0.5F, textColor);
            GlStateManager.popMatrix();
        }

        String countStr = countLabels[code];
        if (countStr != null) {
            GlStateManager.pushMatrix();
            GlStateManager.translate(x2 - 2.0F, y2 - 2.0F, 0.0F);
            GlStateManager.scale(0.65F, 0.65F, 1.0F);
            FontRenderer font = mc.fontRenderer;
            font.drawString(
                countStr, -font.getStringWidth(countStr), -font.FONT_HEIGHT, isConflict ? 0xFFFF6666 : 0xFFAAD4FF
            );
            GlStateManager.popMatrix();
        }
    }

    private void drawKeyTooltip(KeyCap key, int mouseX, int mouseY) {
        List<String> lines = new ArrayList<>();
        int filteredMask = KeyModifier.filterMask(activeModifiersMask, key.keyCode());
        String comboName = KeyModifier.getLocalizedComboName(filteredMask, key.keyCode());
        lines.add(TextFormatting.WHITE + ((comboName != null && !comboName.isEmpty()) ? comboName : key.label()));

        List<KeyBinding> bound = getActiveBindings(key.keyCode());
        if (bound.isEmpty()) {
            lines.add(I18n.format("cleanroom.gui.controls.layout.free"));
        } else {
            boolean hasConflict = conflictingKeys[key.keyCode()];
            lines.add(I18n.format(
                hasConflict ? "cleanroom.gui.controls.layout.conflict" : "cleanroom.gui.controls.layout.used",
                bound.size()
            ));

            for (KeyBinding kb : bound) {
                List<KeyBinding> conflicts = bindingConflicts.getOrDefault(kb, Collections.emptyList());
                TextFormatting nameColor = conflicts.isEmpty() ? TextFormatting.GRAY : TextFormatting.RED;
                String desc = I18n.format(kb.getKeyDescription());
                String cat = I18n.format(kb.getKeyCategory());
                String mod = kb.getModName();
                lines.add(nameColor + " - " + desc + TextFormatting.DARK_GRAY + " [" + mod + " / " + cat + "]");

                for (KeyBinding other : conflicts) {
                    if (other.getKeyCode() != key.keyCode() || other.getKeyModifiersMask() != filteredMask) {
                        lines.add(I18n.format(
                            "cleanroom.gui.controls.layout.conflict_with", I18n.format(other.getKeyDescription()),
                            other.getDisplayName()
                        ));
                    }
                }
            }
        }

        int otherCount = otherModifierCounts[key.keyCode()];
        if (otherCount > 0) {
            lines.add(I18n.format("cleanroom.gui.controls.layout.other_modifiers", otherCount));
        }

        parent.drawHoveringText(lines, mouseX, mouseY);
        GlStateManager.disableLighting();
    }

    private BufferBuilder beginButtons() {
        mc.getTextureManager().bindTexture(WIDGETS_TEX);
        GlStateManager.enableTexture2D();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO
        );
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        BufferBuilder buf = Tessellator.getInstance().getBuffer();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
        return buf;
    }

    private void endButtons() {
        Tessellator.getInstance().draw();
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.disableBlend();
    }

    private void emitButtonQuads(BufferBuilder buf, int x1, int y1, int x2, int y2, int tintColor) {
        int w = x2 - x1;
        int h = y2 - y1;
        if (w <= 0 || h <= 0) {
            return;
        }

        int a = (tintColor >>> 24) & 0xFF;
        int r = (tintColor >>> 16) & 0xFF;
        int g = (tintColor >>> 8) & 0xFF;
        int b = tintColor & 0xFF;

        int leftW = (w <= 10) ? 1 : 3;
        int rightW = (w <= 10) ? 1 : 3;
        int topH = (h <= 10) ? 1 : 3;
        int bottomH = (h <= 10) ? 1 : 4;

        int midW = w - leftW - rightW;
        int midH = h - topH - bottomH;
        int srcMidW = BTN_TEX_W - 6;
        int srcMidH = BTN_TEX_H - 7;

        emitQuad(buf, x1, y1, BTN_TEX_X, BTN_TEX_Y, leftW, topH, r, g, b, a);
        emitQuad(buf, x2 - rightW, y1, BTN_TEX_X + BTN_TEX_W - rightW, BTN_TEX_Y, rightW, topH, r, g, b, a);
        emitQuad(buf, x1, y2 - bottomH, BTN_TEX_X, BTN_TEX_Y + BTN_TEX_H - bottomH, leftW, bottomH, r, g, b, a);
        emitQuad(
            buf, x2 - rightW, y2 - bottomH, BTN_TEX_X + BTN_TEX_W - rightW, BTN_TEX_Y + BTN_TEX_H - bottomH,
            rightW, bottomH, r, g, b, a
        );

        for (int ox = 0; ox < midW; ox += srcMidW) {
            int cw = Math.min(srcMidW, midW - ox);
            emitQuad(buf, x1 + leftW + ox, y1, BTN_TEX_X + 3, BTN_TEX_Y, cw, topH, r, g, b, a);
            emitQuad(
                buf, x1 + leftW + ox, y2 - bottomH, BTN_TEX_X + 3, BTN_TEX_Y + BTN_TEX_H - bottomH,
                cw, bottomH, r, g, b, a
            );
        }

        for (int oy = 0; oy < midH; oy += srcMidH) {
            int ch = Math.min(srcMidH, midH - oy);
            emitQuad(buf, x1, y1 + topH + oy, BTN_TEX_X, BTN_TEX_Y + 3, leftW, ch, r, g, b, a);
            emitQuad(
                buf, x2 - rightW, y1 + topH + oy, BTN_TEX_X + BTN_TEX_W - rightW, BTN_TEX_Y + 3,
                rightW, ch, r, g, b, a
            );
        }

        for (int oy = 0; oy < midH; oy += srcMidH) {
            int ch = Math.min(srcMidH, midH - oy);
            for (int ox = 0; ox < midW; ox += srcMidW) {
                int cw = Math.min(srcMidW, midW - ox);
                emitQuad(buf, x1 + leftW + ox, y1 + topH + oy, BTN_TEX_X + 3, BTN_TEX_Y + 3, cw, ch, r, g, b, a);
            }
        }
    }

    private void emitQuad(BufferBuilder buf, int x, int y, int u, int v, int w, int h, int r, int g, int b, int a) {
        float s = 0.00390625F;
        buf.pos(x, y + h, this.zLevel).tex(u * s, (v + h) * s).color(r, g, b, a).endVertex();
        buf.pos(x + w, y + h, this.zLevel).tex((u + w) * s, (v + h) * s).color(r, g, b, a).endVertex();
        buf.pos(x + w, y, this.zLevel).tex((u + w) * s, v * s).color(r, g, b, a).endVertex();
        buf.pos(x, y, this.zLevel).tex(u * s, v * s).color(r, g, b, a).endVertex();
    }

    private void drawBorder(int x1, int y1, int x2, int y2, int color) {
        drawRect(x1, y1, x2, y1 + 1, color);
        drawRect(x1, y2 - 1, x2, y2, color);
        drawRect(x1, y1, x1 + 1, y2, color);
        drawRect(x2 - 1, y1, x2, y2, color);
    }

    private void recomputeLayoutMetrics() {
        int topBarHeight = 26;
        int padX = 12;
        int padY = 10;

        float availW = Math.max(1.0F, (right - left) - padX * 2.0F);
        float availH = Math.max(1.0F, (bottom - top) - topBarHeight - padY * 2.0F);

        this.unitSize = Math.min(availW / TOTAL_UNITS_X, availH / TOTAL_UNITS_Y);
        float boardW = TOTAL_UNITS_X * unitSize;
        float boardH = TOTAL_UNITS_Y * unitSize;

        this.originX = left + ((right - left) - boardW) / 2.0F;
        this.originY = top + topBarHeight + ((bottom - top - topBarHeight) - boardH) / 2.0F;

        FontRenderer font = mc.fontRenderer;
        int n = LAYOUT.size();
        for (int i = 0; i < n; i++) {
            KeyCap k = LAYOUT.get(i);
            int x1 = Math.round(originX + k.x() * unitSize) + 1;
            int y1 = Math.round(originY + k.y() * unitSize) + 1;
            int x2 = Math.round(originX + (k.x() + k.w()) * unitSize) - 1;
            int y2 = Math.round(originY + (k.y() + k.h()) * unitSize) - 1;
            keyX1[i] = x1;
            keyY1[i] = y1;
            keyX2[i] = x2;
            keyY2[i] = y2;

            int tw = font.getStringWidth(k.label());
            keyLabelW[i] = tw;
            float maxW = (x2 - x1) - 4.0F;
            float maxH = (y2 - y1) - 4.0F;
            keyLabelScale[i] = (tw <= 0 || maxW <= 2.0F || maxH <= 2.0F)
                ? 0.0F
                : Math.min(1.0F, Math.min(maxW / tw, maxH / font.FONT_HEIGHT));
        }

        this.tabY = top + 6;
        int cursorX = left + 10;
        for (int i = 0; i < MODIFIER_BUTTONS.length; i++) {
            int w = Math.max(30, font.getStringWidth(getModifierLabel(MODIFIER_BUTTONS[i])) + 10);
            tabX[i] = cursorX;
            tabW[i] = w;
            cursorX += w + 4;
        }

        legendLabels[0] = I18n.format("cleanroom.gui.controls.mode.conflict");
        legendLabels[1] = I18n.format("cleanroom.gui.controls.mode.used");
        legendLabels[2] = I18n.format("cleanroom.gui.controls.mode.free");

        this.legendY = tabY + 3;
        int cursorRight = right - 10;
        for (int i = 0; i < legendLabels.length; i++) {
            int textW = font.getStringWidth(legendLabels[i]);
            int textX = cursorRight - textW;
            int swatchLeft = textX - 3 - LEGEND_SWATCH_SIZE;
            legendTextX[i] = textX;
            legendSwatchX[i] = swatchLeft;
            cursorRight = swatchLeft - 8;
        }
    }

    private List<KeyBinding> getActiveBindings(int keyCode) {
        List<KeyBinding> list = (keyCode >= 0 && keyCode < 256) ? activeBindings[keyCode] : null;
        return list != null ? list : Collections.emptyList();
    }

    private int findHoveredTab(int mouseX, int mouseY) {
        if (mouseY < tabY || mouseY >= tabY + TAB_HEIGHT) {
            return -1;
        }
        for (int i = 0; i < MODIFIER_BUTTONS.length; i++) {
            if (mouseX >= tabX[i] && mouseX < tabX[i] + tabW[i]) {
                return i;
            }
        }
        return -1;
    }

    private int findHoveredKey(int mouseX, int mouseY) {
        for (int i = 0; i < LAYOUT.size(); i++) {
            if (isInside(mouseX, mouseY, keyX1[i], keyY1[i], keyX2[i], keyY2[i])) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isInside(int mx, int my, int x1, int y1, int x2, int y2) {
        return mx >= x1 && mx < x2 && my >= y1 && my < y2;
    }

    private int computeBindingsHash() {
        int hash = activeModifiersMask * 31;
        for (KeyBinding kb : mc.gameSettings.keyBindings) {
            hash = hash * 31 + kb.getKeyCode();
            hash = hash * 31 + kb.getKeyModifiersMask();
        }
        return hash;
    }

    private boolean isModifierButtonActive(KeyModifier mod) {
        if (mod == KeyModifier.NONE) {
            return activeModifiersMask == KeyModifier.MASK_NONE;
        }
        return mod.has(activeModifiersMask);
    }

    private boolean isKeyInActiveModifiers(int keyCode) {
        if (activeModifiersMask == KeyModifier.MASK_NONE) {
            return false;
        }
        KeyModifier keyMod = KeyModifier.getKeyModifier(keyCode);
        return keyMod != KeyModifier.NONE && keyMod.has(activeModifiersMask);
    }

    private void playClickSound() {
        mc.getSoundHandler().playSound(PositionedSoundRecord.getMasterRecord(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    private static String getModifierLabel(KeyModifier mod) {
        return switch (mod) {
            case CONTROL -> "Ctrl";
            case SHIFT -> "Shift";
            case ALT -> "Alt";
            case NONE -> "None";
        };
    }

    private static int brighten(int argb, int delta) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, ((argb >>> 16) & 0xFF) + delta);
        int g = Math.min(255, ((argb >>> 8) & 0xFF) + delta);
        int b = Math.min(255, (argb & 0xFF) + delta);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private record KeyCap(int keyCode, String label, float x, float y, float w, float h) {

        KeyCap(int keyCode, String label, float x, float y, float w) {
            this(keyCode, label, x, y, w, 1.0F);
        }

        KeyCap(int keyCode, String label, float x, float y) {
            this(keyCode, label, x, y, 1.0F, 1.0F);
        }

    }

    private static List<KeyCap> buildAnsiLayout() {
        List<KeyCap> keys = new ArrayList<>(104);
        final float navX = 15.45F;
        final float numX = 18.90F;

        keys.add(new KeyCap(Keyboard.KEY_ESCAPE, "Esc", 0.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F1, "F1", 2.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F2, "F2", 3.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F3, "F3", 4.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F4, "F4", 5.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F5, "F5", 6.5F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F6, "F6", 7.5F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F7, "F7", 8.5F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F8, "F8", 9.5F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F9, "F9", 11.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F10, "F10", 12.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F11, "F11", 13.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_F12, "F12", 14.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_SYSRQ, "PrtSc", navX, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_SCROLL, "ScrLk", navX + 1.0F, 0.0F));
        keys.add(new KeyCap(Keyboard.KEY_PAUSE, "Pause", navX + 2.0F, 0.0F));

        float r1 = 1.35F;
        keys.add(new KeyCap(Keyboard.KEY_GRAVE, "`", 0.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_1, "1", 1.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_2, "2", 2.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_3, "3", 3.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_4, "4", 4.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_5, "5", 5.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_6, "6", 6.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_7, "7", 7.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_8, "8", 8.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_9, "9", 9.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_0, "0", 10.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_MINUS, "-", 11.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_EQUALS, "=", 12.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_BACK, "Bksp", 13.0F, r1, 2.0F));
        keys.add(new KeyCap(Keyboard.KEY_INSERT, "Ins", navX, r1));
        keys.add(new KeyCap(Keyboard.KEY_HOME, "Home", navX + 1.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_PRIOR, "PgUp", navX + 2.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_NUMLOCK, "Num", numX, r1));
        keys.add(new KeyCap(Keyboard.KEY_DIVIDE, "/", numX + 1.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_MULTIPLY, "*", numX + 2.0F, r1));
        keys.add(new KeyCap(Keyboard.KEY_SUBTRACT, "-", numX + 3.0F, r1));

        float r2 = 2.35F;
        keys.add(new KeyCap(Keyboard.KEY_TAB, "Tab", 0.0F, r2, 1.5F));
        keys.add(new KeyCap(Keyboard.KEY_Q, "Q", 1.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_W, "W", 2.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_E, "E", 3.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_R, "R", 4.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_T, "T", 5.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_Y, "Y", 6.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_U, "U", 7.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_I, "I", 8.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_O, "O", 9.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_P, "P", 10.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_LBRACKET, "[", 11.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_RBRACKET, "]", 12.5F, r2));
        keys.add(new KeyCap(Keyboard.KEY_BACKSLASH, "\\", 13.5F, r2, 1.5F));
        keys.add(new KeyCap(Keyboard.KEY_DELETE, "Del", navX, r2));
        keys.add(new KeyCap(Keyboard.KEY_END, "End", navX + 1.0F, r2));
        keys.add(new KeyCap(Keyboard.KEY_NEXT, "PgDn", navX + 2.0F, r2));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD7, "7", numX, r2));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD8, "8", numX + 1.0F, r2));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD9, "9", numX + 2.0F, r2));
        keys.add(new KeyCap(Keyboard.KEY_ADD, "+", numX + 3.0F, r2, 1.0F, 2.0F));

        float r3 = 3.35F;
        keys.add(new KeyCap(Keyboard.KEY_CAPITAL, "Caps", 0.0F, r3, 1.75F));
        keys.add(new KeyCap(Keyboard.KEY_A, "A", 1.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_S, "S", 2.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_D, "D", 3.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_F, "F", 4.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_G, "G", 5.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_H, "H", 6.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_J, "J", 7.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_K, "K", 8.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_L, "L", 9.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_SEMICOLON, ";", 10.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_APOSTROPHE, "'", 11.75F, r3));
        keys.add(new KeyCap(Keyboard.KEY_RETURN, "Enter", 12.75F, r3, 2.25F));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD4, "4", numX, r3));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD5, "5", numX + 1.0F, r3));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD6, "6", numX + 2.0F, r3));

        float r4 = 4.35F;
        keys.add(new KeyCap(Keyboard.KEY_LSHIFT, "Shift", 0.0F, r4, 2.25F));
        keys.add(new KeyCap(Keyboard.KEY_Z, "Z", 2.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_X, "X", 3.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_C, "C", 4.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_V, "V", 5.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_B, "B", 6.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_N, "N", 7.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_M, "M", 8.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_COMMA, ",", 9.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_PERIOD, ".", 10.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_SLASH, "/", 11.25F, r4));
        keys.add(new KeyCap(Keyboard.KEY_RSHIFT, "RShift", 12.25F, r4, 2.75F));
        keys.add(new KeyCap(Keyboard.KEY_UP, "^", navX + 1.0F, r4));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD1, "1", numX, r4));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD2, "2", numX + 1.0F, r4));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD3, "3", numX + 2.0F, r4));
        keys.add(new KeyCap(Keyboard.KEY_NUMPADENTER, "Ent", numX + 3.0F, r4, 1.0F, 2.0F));

        float r5 = 5.35F;
        keys.add(new KeyCap(Keyboard.KEY_LCONTROL, "Ctrl", 0.0F, r5, 1.25F));
        keys.add(new KeyCap(Keyboard.KEY_LMETA, "Win", 1.25F, r5, 1.25F));
        keys.add(new KeyCap(Keyboard.KEY_LMENU, "Alt", 2.50F, r5, 1.25F));
        keys.add(new KeyCap(Keyboard.KEY_SPACE, "Space", 3.75F, r5, 6.25F));
        keys.add(new KeyCap(Keyboard.KEY_RMENU, "RAlt", 10.00F, r5, 1.25F));
        keys.add(new KeyCap(Keyboard.KEY_RMETA, "RWin", 11.25F, r5, 1.25F));
        keys.add(new KeyCap(Keyboard.KEY_APPS, "Menu", 12.50F, r5, 1.25F));
        keys.add(new KeyCap(Keyboard.KEY_RCONTROL, "RCtrl", 13.75F, r5, 1.25F));
        keys.add(new KeyCap(Keyboard.KEY_LEFT, "<", navX, r5));
        keys.add(new KeyCap(Keyboard.KEY_DOWN, "v", navX + 1.0F, r5));
        keys.add(new KeyCap(Keyboard.KEY_RIGHT, ">", navX + 2.0F, r5));
        keys.add(new KeyCap(Keyboard.KEY_NUMPAD0, "0", numX, r5, 2.0F));
        keys.add(new KeyCap(Keyboard.KEY_DECIMAL, ".", numX + 2.0F, r5));

        return Collections.unmodifiableList(keys);
    }

}
