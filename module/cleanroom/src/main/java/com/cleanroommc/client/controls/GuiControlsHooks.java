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

import it.unimi.dsi.fastutil.ints.IntArrayList;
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

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

@SideOnly(Side.CLIENT)
public final class GuiControlsHooks {

    public static final String TRANSLATE_LAYOUT = "cleanroom.gui.controls.layout";

    private static final IntArrayList maskPriority = IntArrayList.of(
        KeyModifier.MASK_SHIFT, KeyModifier.MASK_CONTROL, KeyModifier.MASK_CONTROL | KeyModifier.MASK_SHIFT,
        KeyModifier.MASK_ALT, KeyModifier.MASK_ALT | KeyModifier.MASK_SHIFT,
        KeyModifier.MASK_ALT | KeyModifier.MASK_CONTROL,
        KeyModifier.MASK_ALT | KeyModifier.MASK_CONTROL | KeyModifier.MASK_SHIFT
    );

    private GuiControlsHooks() { }

    public static void reset() {
        SortBy.mode = SortBy.NAME;
        GroupBy.mode = GroupBy.CATEGORY;
        FilterBy.mode = FilterBy.NONE;
    }

    public static int compareKey(KeyBinding bind1, KeyBinding bind2, Object2IntOpenHashMap<String> categoryOrder) {
        if (SortBy.mode == SortBy.CATEGORY) {
            if (bind1.getKeyCategory().equals(bind2.getKeyCategory())) {
                return I18n.format(bind1.getKeyDescription()).compareTo(I18n.format(bind2.getKeyDescription()));
            }
        } else if (GroupBy.isSameGroup(bind1, bind2)) {
            switch (SortBy.mode) {
                case NAME -> {
                    return I18n.format(bind1.getKeyDescription()).compareTo(I18n.format(bind2.getKeyDescription()));
                }
                case KEY -> {
                    if ((bind1.getKeyModifiersMask() | bind2.getKeyModifiersMask()) == KeyModifier.MASK_NONE ||
                        bind1.getKeyModifiersMask() == bind2.getKeyModifiersMask()) {
                        String name1 = bind1.getDisplayName();
                        String name2 = bind2.getDisplayName();
                        if (name1.equals(name2)) {
                            return I18n.format(bind1.getKeyDescription())
                                .compareTo(I18n.format(bind2.getKeyDescription()));
                        } else {
                            if (name1.equals("NONE")) {
                                return -1;
                            } else if (name2.equals("NONE")) {
                                return 1;
                            } else {
                                return (name1.length() == name2.length()
                                    ? name1.compareTo(name2)
                                    : (name1.length() > name2.length() ? 1 : -1));
                            }
                        }
                    } else if (bind1.getKeyModifiersMask() == KeyModifier.MASK_NONE &&
                        bind2.getKeyModifiersMask() != KeyModifier.MASK_NONE) {
                        return -1;
                    } else if (bind1.getKeyModifiersMask() != KeyModifier.MASK_NONE &&
                        bind2.getKeyModifiersMask() == KeyModifier.MASK_NONE) {
                        return 1;
                    } else {
                        return Integer.compare(
                            maskPriority.indexOf(bind1.getKeyModifiersMask()),
                            maskPriority.indexOf(bind2.getKeyModifiersMask())
                        );
                    }
                }
                default -> { }
            }
        }

        int c1 = categoryOrder.getInt(bind1.getKeyCategory());
        int c2 = categoryOrder.getInt(bind2.getKeyCategory());
        if (c1 == -1 && c2 == -1) {
            return I18n.format(bind1.getKeyCategory()).compareTo(I18n.format(bind2.getKeyCategory()));
        }
        return Integer.compare(c2, c1);
    }

    public static boolean search(KeyBinding keyBinding, List<SearchTokenizer.Token> tokens) {
        for (SearchTokenizer.Token token : tokens) {
            if (token.mapping()) {
                String[] kv = token.text().split(":", 2);
                KeyInfo info = KeyInfo.get(kv[0]);
                if (info == null) {
                    continue;
                }

                if (!info.contains(keyBinding, kv[1])) {
                    return false;
                }
            } else if (!KeyInfo.NAME.contains(keyBinding, token.text())) {
                return false;
            }
        }
        return true;
    }

    public static void buildKeyBindingList(
        GuiKeyBindingList gui, GuiControls parentGui, Consumer<String> addCategory,
        Consumer<KeyBinding> addKeyBinding) {
        KeyBinding[] akeybinding = ArrayUtils.clone(parentGui.mc.gameSettings.keyBindings);
        Arrays.sort(akeybinding);
        String s = null;

        List<SearchTokenizer.Token> tokens = SearchTokenizer.tokenize(parentGui.currentSearch());

        for (KeyBinding keybinding : akeybinding) {
            if (!FilterBy.mode.check(keybinding)) {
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

    public enum SortBy implements IncrementalEnum {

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

        public static void next(GuiButton button) {
            mode = modes[(mode.ordinal() + 1) % modes.length];
            button.displayString = mode.translateText();
        }

        public String buttonKey() {
            return TRANSLATE_KEY;
        }

        public String modeKey() {
            return modeKey;
        }

    }

    public enum GroupBy implements IncrementalEnum {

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

        public static boolean isSameGroup(KeyBinding bind1, KeyBinding bind2) {
            return switch (mode) {
                case NONE -> true;
                case CATEGORY -> bind1.getKeyCategory().equals(bind2.getKeyCategory());
                case MOD -> bind1.getModName().equals(bind2.getModName());
            };
        }

        public static GroupBy mode() {
            return mode;
        }

        public static void next(GuiButton button) {
            mode = modes[(mode.ordinal() + 1) % modes.length];
            button.displayString = mode.translateText();
        }

        public String buttonKey() {
            return TRANSLATE_KEY;
        }

        public String modeKey() {
            return modeKey;
        }

    }

    public enum FilterBy implements IncrementalEnum {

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

        public static void next(GuiButton button) {
            mode = modes[(mode.ordinal() + 1) % modes.length];
            button.displayString = mode.translateText();
        }

        public boolean check(KeyBinding key) {
            return switch (this) {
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

    interface IncrementalEnum {

        String buttonKey();

        String modeKey();

        default String translateText() {
            return I18n.format(this.buttonKey(), I18n.format(this.modeKey()));
        }

    }

}
