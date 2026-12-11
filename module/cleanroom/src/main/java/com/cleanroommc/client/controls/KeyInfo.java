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

import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import org.apache.commons.lang3.Strings;

import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.text.TextFormatting;

import java.util.function.Function;

public enum KeyInfo implements Comparable<KeyInfo> {

    CATEGORY(k -> I18n.format(k.getKeyCategory())),
    NAME(k -> I18n.format(k.getKeyDescription())),
    KEY(KeyBinding::getDisplayName),
    MOD(KeyBinding::getModName);

    private static final Object2ObjectMap<String, KeyInfo> instances = new Object2ObjectArrayMap<>(4);

    static {
        for (KeyInfo key : values()) {
            instances.put(key.name().toLowerCase(), key);
        }
    }

    private final Function<KeyBinding, String> stringsGetter;

    KeyInfo(Function<KeyBinding, String> stringsGetter) {
        this.stringsGetter = stringsGetter;
    }

    public static KeyInfo get(String key) {
        return instances.get(key);
    }

    private static String removeChatFormatting(String string) {
        String withoutFormattingCodes = TextFormatting.getTextWithoutFormattingCodes(string);
        return (withoutFormattingCodes == null) ? "" : withoutFormattingCodes;
    }

    public boolean contains(KeyBinding keyBinding, String searchQuery) {
        return Strings.CI.contains(removeChatFormatting(stringsGetter.apply(keyBinding)), searchQuery);
    }

}
