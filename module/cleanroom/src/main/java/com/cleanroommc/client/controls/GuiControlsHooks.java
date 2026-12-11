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

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.apache.commons.lang3.ArrayUtils;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiControls;
import net.minecraft.client.gui.GuiKeyBindingList;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.input.Keyboard;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

@SideOnly(Side.CLIENT)
public final class GuiControlsHooks {

    private static final int[] DEFAULT_MASK_PRIORITY = {
        KeyModifier.MASK_NONE,
        KeyModifier.MASK_SHIFT,
        KeyModifier.MASK_CONTROL,
        KeyModifier.MASK_CONTROL | KeyModifier.MASK_SHIFT,
        KeyModifier.MASK_ALT,
        KeyModifier.MASK_ALT | KeyModifier.MASK_SHIFT,
        KeyModifier.MASK_ALT | KeyModifier.MASK_CONTROL,
        KeyModifier.MASK_ALT | KeyModifier.MASK_CONTROL | KeyModifier.MASK_SHIFT
    };

    private static int[] maskRank = buildMaskRank(DEFAULT_MASK_PRIORITY);

    private GuiControlsHooks() { }

    public static void reset() {
        SortBy.mode = SortBy.NAME;
        GroupBy.mode = GroupBy.CATEGORY;
        FilterBy.mode = FilterBy.NONE;
    }

    public static int compareKey(KeyBinding bind1, KeyBinding bind2, Object2IntOpenHashMap<String> categoryOrder) {
        int groupCmp = switch (GroupBy.mode) {
            case CATEGORY -> compareCategory(bind1, bind2, categoryOrder);
            case MOD -> bind1.getModName().compareTo(bind2.getModName());
            case NONE -> 0;
        };
        if (groupCmp != 0) {
            return groupCmp;
        }

        return switch (SortBy.mode) {
            case CATEGORY -> {
                if (GroupBy.mode != GroupBy.CATEGORY) {
                    int catCmp = compareCategory(bind1, bind2, categoryOrder);
                    if (catCmp != 0) {
                        yield catCmp;
                    }
                }
                yield compareDescription(bind1, bind2);
            }
            case NAME -> compareDescription(bind1, bind2);
            case KEY -> compareKeyBinding(bind1, bind2);
        };
    }

    public static void setMaskPriority(int[] priority) {
        maskRank = buildMaskRank((priority != null && priority.length > 0) ? priority : DEFAULT_MASK_PRIORITY);
    }

    public static void buildKeyBindingList(
        GuiKeyBindingList gui, GuiControls parentGui, Consumer<String> addCategory,
        Consumer<KeyBinding> addKeyBinding) {
        KeyBinding[] akeybinding = ArrayUtils.clone(parentGui.mc.gameSettings.keyBindings);
        Arrays.sort(akeybinding);
        String s = null;

        List<SearchTokenizer.Token> tokens = SearchTokenizer.tokenize(parentGui.currentSearch());

        for (KeyBinding keybinding : akeybinding) {
            if (!FilterBy.filter(keybinding)) {
                continue;
            }

            if (!GuiControlsHooks.search(keybinding, tokens)) {
                continue;
            }

            String s1 = keybinding.getKeyCategory();
            if (GroupBy.isCategory() && !s1.equals(s)) {
                s = s1;
                addCategory.accept(s1);
            }

            s1 = keybinding.getModName();
            if (GroupBy.isMod() && !s1.equals(s)) {
                s = s1;
                addCategory.accept(s1);
            }

            int j = parentGui.mc.fontRenderer.getStringWidth(I18n.format(keybinding.getKeyDescription()));
            if (j > gui.getMaxListLabelWidth()) {
                gui.setMaxListLabelWidth(j);
            }

            addKeyBinding.accept(keybinding);
        }
    }

    public static boolean toggleLayoutAwareness(GuiButton toUpdate) {
        Keyboard.enableLayoutAwareness(!Keyboard.isLayoutAwarenessEnabled());
        toUpdate.displayString = translateLayoutAwareness();
        return false;
    }

    public static boolean nextSort(GuiButton toUpdate) {
        SortBy.mode = SortBy.modes[(SortBy.mode.ordinal() + 1) % SortBy.modes.length];
        toUpdate.displayString = translateSort();
        return true;
    }

    public static boolean nextGroup(GuiButton toUpdate) {
        GroupBy.mode = GroupBy.modes[(GroupBy.mode.ordinal() + 1) % GroupBy.modes.length];
        toUpdate.displayString = translateGroup();
        return true;
    }

    public static boolean nextFilter(GuiButton toUpdate) {
        FilterBy.mode = FilterBy.modes[(FilterBy.mode.ordinal() + 1) % FilterBy.modes.length];
        toUpdate.displayString = translateFilter();
        return true;
    }

    public static String translateLayoutAwareness() {
        return I18n.format(
            "cleanroom.layout_awareness", org.lwjgl.input.Keyboard.isLayoutAwarenessEnabled() ? "OS" : "LWJGL2"
        );
    }

    public static String translateSort() {
        return I18n.format(SortBy.TRANSLATE_KEY, I18n.format(SortBy.mode.modeKey));
    }

    public static String translateGroup() {
        return I18n.format(GroupBy.TRANSLATE_KEY, I18n.format(GroupBy.mode.modeKey));
    }

    public static String translateFilter() {
        return I18n.format(FilterBy.TRANSLATE_KEY, I18n.format(FilterBy.mode.modeKey));
    }

    private static boolean search(KeyBinding keyBinding, List<SearchTokenizer.Token> tokens) {
        for (SearchTokenizer.Token token : tokens) {
            if (token.key() != null) {
                KeyInfo info = KeyInfo.get(token.key());
                if (info != null && !info.contains(keyBinding, token.value())) {
                    return false;
                }
            } else if (!KeyInfo.NAME.contains(keyBinding, token.value())) {
                return false;
            }
        }
        return true;
    }

    private static int compareCategory(
        KeyBinding bind1, KeyBinding bind2, Object2IntOpenHashMap<String> categoryOrder) {
        String cat1 = bind1.getKeyCategory();
        String cat2 = bind2.getKeyCategory();
        if (cat1.equals(cat2)) {
            return 0;
        }
        int c1 = categoryOrder.getInt(cat1);
        int c2 = categoryOrder.getInt(cat2);
        if (c1 != c2) {
            return Integer.compare(c2, c1);
        }
        return I18n.format(cat1).compareTo(I18n.format(cat2));
    }

    private static int compareDescription(KeyBinding bind1, KeyBinding bind2) {
        return I18n.format(bind1.getKeyDescription()).compareTo(I18n.format(bind2.getKeyDescription()));
    }

    private static int compareKeyBinding(KeyBinding bind1, KeyBinding bind2) {
        int mask1 = bind1.getKeyModifiersMask();
        int mask2 = bind2.getKeyModifiersMask();
        if (mask1 != mask2) {
            return Integer.compare(maskOrder(mask1), maskOrder(mask2));
        }

        int code1 = bind1.getKeyCode();
        int code2 = bind2.getKeyCode();
        if (code1 == code2) {
            return compareDescription(bind1, bind2);
        }
        if (code1 == 0) {
            return -1;
        }
        if (code2 == 0) {
            return 1;
        }

        String name1 = bind1.getDisplayName();
        String name2 = bind2.getDisplayName();
        int lenCmp = Integer.compare(name1.length(), name2.length());
        return lenCmp != 0 ? lenCmp : name1.compareTo(name2);
    }

    private static int[] buildMaskRank(int[] priority) {
        int maxMask = 0;
        for (int mask : priority) {
            if (mask > maxMask) {
                maxMask = mask;
            }
        }
        int[] rank = new int[++maxMask];
        Arrays.fill(rank, ++maxMask);
        for (int i = 0; i < priority.length; i++) {
            int mask = priority[i];
            if (mask >= 0 && rank[mask] == maxMask) {
                rank[mask] = i;
            }
        }
        return rank;
    }

    private static int maskOrder(int mask) {
        int[] rank = maskRank;
        return (mask >= 0 && mask < rank.length) ? rank[mask] : Integer.MAX_VALUE;
    }

    private enum SortBy {

        CATEGORY,
        NAME,
        KEY;
        private static final String TRANSLATE_KEY = "cleanroom.gui.controls.sort";
        private static final SortBy[] modes = { CATEGORY, NAME, KEY };

        private static SortBy mode;

        private final String modeKey = "cleanroom.gui.controls.mode." + this.name().toLowerCase();

        public static SortBy mode() {
            return mode;
        }

        public String buttonKey() {
            return TRANSLATE_KEY;
        }

        public String modeKey() {
            return modeKey;
        }

    }

    private enum GroupBy {

        CATEGORY,
        MOD,
        NONE;
        private static final String TRANSLATE_KEY = "cleanroom.gui.controls.group";
        private static final GroupBy[] modes = { CATEGORY, MOD, NONE };

        private static GroupBy mode;

        private final String modeKey = "cleanroom.gui.controls.mode." + this.name().toLowerCase();

        public static boolean isCategory() {
            return mode == CATEGORY;
        }

        public static boolean isMod() {
            return mode == MOD;
        }

        public static GroupBy mode() {
            return mode;
        }

        public String buttonKey() {
            return TRANSLATE_KEY;
        }

        public String modeKey() {
            return modeKey;
        }

    }

    private enum FilterBy {

        NONE,
        CONFLICT,
        FREE;

        private static final String TRANSLATE_KEY = "cleanroom.gui.controls.filter";
        private static final FilterBy[] modes = { NONE, CONFLICT, FREE };

        private static FilterBy mode;

        private final String modeKey = "cleanroom.gui.controls.mode." + this.name().toLowerCase();

        public static FilterBy mode() {
            return mode;
        }

        private static boolean filter(KeyBinding key) {
            return switch (mode) {
                case CONFLICT -> {
                    if (key.getKeyCode() != 0) {
                        for (KeyBinding keybinding : Minecraft.getMinecraft().gameSettings.keyBindings) {
                            if (key != keybinding && key.conflicts(keybinding)) {
                                yield true;
                            }
                        }
                    }
                    yield false;
                }
                case FREE -> key.getKeyCode() == 0;
                default -> true;
            };
        }

        public String buttonKey() {
            return TRANSLATE_KEY;
        }

        public String modeKey() {
            return modeKey;
        }

    }

}
