/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.cleanroom.util.Translatable;

import net.minecraft.util.text.TextComponentTranslation;

import java.util.List;

/**
 * A named, interned set of one {@link Labelable}'s elements. Safe to store in a static field before loading.
 * {@snippet lang = java:
 * static final Label<ItemStack> IRON_INGOTS = Labels.ITEM.label("cleanroom:ingots/iron");
 * if (IRON_INGOTS.has(stack)) { ... }
 * }
 */
public final class Label<T> implements LabelView<T>, Namespaced, Translatable {

    private final LabelableImpl<T> labelable;
    private final Identifier id;
    private final int ordinal;
    private final String translationKey;

    Label(LabelableImpl<T> labelable, Identifier id, int ordinal) {
        this.labelable = labelable;
        this.id = id;
        this.ordinal = ordinal;
        this.translationKey = labelable.translationPrefix() + id.namespace() + '.' + id.path().replace('/', '.');
    }

    @Override
    public Labelable<T> labelable() {
        return labelable;
    }

    @Override
    public String namespace() {
        return id.namespace();
    }

    @Override
    public String path() {
        return id.path();
    }

    public Identifier id() {
        return id;
    }

    @Override
    public boolean has(T element) {
        return labelable.live().has(this, element);
    }

    @Override
    public List<T> get() {
        return labelable.live().values(this);
    }

    @Override
    public int size() {
        return labelable.live().size(this);
    }

    @Override
    public boolean isEmpty() {
        return labelable.live().isEmpty(this);
    }

    /**
     * Whether any layer in the live index defines this label, even if it currently holds no elements.
     */
    public boolean isDefined() {
        return labelable.live().isDefined(this);
    }

    @Override
    public LabelView<T> in(LabelIndex<T> index) {
        LabelableImpl.checkOwner(labelable, index.labelable(), this);
        return new DerivedLabel.Pinned<>(this, index);
    }

    @Override
    public String translationKey() {
        return translationKey;
    }

    @Override
    public String translatedName() {
        return new TextComponentTranslation(translationKey).getFormattedText();
    }

    @Override
    public String toString() {
        return "#" + id;
    }

    int ordinal() {
        return ordinal;
    }

    LabelableImpl<T> impl() {
        return labelable;
    }

}
