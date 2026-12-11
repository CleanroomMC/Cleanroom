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

import com.google.common.base.Preconditions;

import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;

public final class KeyBindingBuilder {

    private String name;
    private String category;
    private String modName;
    private int modifiers;
    private int keyCode;
    private IKeyConflictContext keyConflictContext;

    private KeyBindingBuilder() { }

    public static KeyBindingBuilder builder() {
        return new KeyBindingBuilder();
    }

    public KeyBindingBuilder name(String name) {
        this.name = name;
        return this;
    }

    public KeyBindingBuilder category(String category) {
        this.category = category;
        return this;
    }

    public KeyBindingBuilder modName(String modName) {
        this.modName = modName;
        return this;
    }

    public KeyBindingBuilder modifiers(KeyModifier... modifiers) {
        this.modifiers = KeyModifier.toMask(modifiers);
        return this;
    }

    public KeyBindingBuilder modifiers(int modifiers) {
        this.modifiers = modifiers;
        return this;
    }

    public KeyBindingBuilder keyCode(int keyCode) {
        this.keyCode = keyCode;
        return this;
    }

    public KeyBindingBuilder keyConflictContext(IKeyConflictContext keyConflictContext) {
        this.keyConflictContext = keyConflictContext;
        return this;
    }

    public KeyBinding build() {
        Preconditions.checkArgument(name != null && !name.isEmpty(), "KeyBinding name is required");
        Preconditions.checkArgument(category != null && !category.isEmpty(), "KeyBinding category is required");

        if (keyConflictContext == null) {
            keyConflictContext = KeyConflictContext.UNIVERSAL;
        }

        return new KeyBinding(
            name, category, modName, keyCode, KeyModifier.filterMask(modifiers, keyCode), keyConflictContext
        );
    }

}
