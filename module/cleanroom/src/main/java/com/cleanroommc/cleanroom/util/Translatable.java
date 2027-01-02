/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

/**
 * Something named by a language file key that can format its localized display text without exposing Minecraft's text
 * component types.
 */
public interface Translatable {

    /**
     * The language key, such as {@code label.item.cleanroom.ingots.iron}.
     */
    String translationKey();

    /**
     * The localized display text for {@link #translationKey()}.
     */
    String translatedName();

}
