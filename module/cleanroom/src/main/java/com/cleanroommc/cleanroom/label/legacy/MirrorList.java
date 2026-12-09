/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label.legacy;

import com.cleanroommc.cleanroom.common.crafting.CraftingLookup;

import net.minecraft.item.ItemStack;
import net.minecraft.util.NonNullList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * One ore name's list, the same object for the whole run. Exposes an immutable {@link Snapshot} replaced atomically so
 * readers on any thread never see a torn pair of {@code shown}, {@code tested}, and {@code matching}. Writes through it
 * become edits at the top of the mods band, as script mods expect of {@code OreDictionary.getOres}.
 */
final class MirrorList extends NonNullList<ItemStack> {

    private final int id;

    private volatile Snapshot snapshot = Snapshot.EMPTY;

    MirrorList(int id) {
        this.id = id;
    }

    private static List<ItemStack> swapped(List<ItemStack> list, int from, int to) {
        List<ItemStack> out = new ArrayList<>(list);
        Collections.swap(out, from, to);
        return List.copyOf(out);
    }

    @Override
    public ItemStack get(int index) {
        return snapshot.shown().get(index);
    }

    @Override
    public int size() {
        return snapshot.shown().size();
    }

    /**
     * An element the list already holds trades places with the one at {@code index}, so sorting and shuffling keep
     * every element. The new order holds until the next bake, and is allowed at any time.
     */
    @Override
    public ItemStack set(int index, ItemStack element) {
        ItemStack was = snapshot.shown().get(index);
        if (OreLabels.move(this, index, element)) {
            return was;
        }
        return OreLabels.editReplace(id, index, element);
    }

    @Override
    public void add(int index, ItemStack element) {
        if (index < 0 || index > snapshot.shown().size()) {
            throw new IndexOutOfBoundsException(index);
        }
        OreLabels.editAdd(id, element, index);
    }

    @Override
    public ItemStack remove(int index) {
        ItemStack was = snapshot.shown().get(index);
        OreLabels.editRemove(id, was);
        return was;
    }

    @Override
    public void clear() {
        OreLabels.editClear(id);
    }

    /**
     * Walks one snapshot, so a concurrent install never moves elements under it.
     */
    @Override
    public Iterator<ItemStack> iterator() {
        List<ItemStack> walked = snapshot.shown();
        return new Iterator<>() {

            private int next;
            private int last = -1;

            @Override
            public boolean hasNext() {
                return next < walked.size();
            }

            @Override
            public ItemStack next() {
                if (next >= walked.size()) {
                    throw new NoSuchElementException();
                }
                last = next;
                return walked.get(next++);
            }

            @Override
            public void remove() {
                if (last < 0) {
                    throw new IllegalStateException();
                }
                OreLabels.editRemove(id, walked.get(last));
                last = -1;
            }

        };
    }

    Snapshot snapshot() {
        return snapshot;
    }

    List<ItemStack> shown() {
        return snapshot.shown();
    }

    List<ItemStack> tested() {
        return snapshot.tested();
    }

    List<ItemStack> matching() {
        return snapshot.matching();
    }

    /**
     * Shows the same elements in another order, which changes no recipe. Caller holds {@code OreLabels.LOCK}.
     */
    void swap(int from, int to) {
        Snapshot current = snapshot;
        List<ItemStack> shown = swapped(current.shown(), from, to);
        List<ItemStack> matching = current.tested().isEmpty() ? shown : swapped(current.matching(), from, to);
        snapshot = new Snapshot(shown, current.tested(), matching);
    }

    void show(List<ItemStack> contents) {
        show(contents, snapshot.tested());
    }

    void show(List<ItemStack> contents, List<ItemStack> tested) {
        List<ItemStack> shown = List.copyOf(contents);
        List<ItemStack> testedCopy = List.copyOf(tested);
        List<ItemStack> matching = shown;
        if (!testedCopy.isEmpty()) {
            matching = new ArrayList<>(shown);
            matching.addAll(testedCopy);
            matching = List.copyOf(matching);
        }
        snapshot = new Snapshot(shown, testedCopy, matching);
        CraftingLookup.invalidate();
    }

    record Snapshot(List<ItemStack> shown, List<ItemStack> tested, List<ItemStack> matching) {

        static final Snapshot EMPTY = new Snapshot(List.of(), List.of(), List.of());

    }

}
