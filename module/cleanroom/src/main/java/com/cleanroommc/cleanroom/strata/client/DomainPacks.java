/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import org.apache.commons.lang3.ArrayUtils;

import net.minecraft.client.resources.IResourcePack;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.RandomAccess;

/**
 * One namespace's packs in vanilla's resource manager. Mods edit this list directly while other threads look resources
 * up. Every edit swaps in a new array, so those threads see whole edits only, and an unchanged array means an unchanged
 * list.
 */
public final class DomainPacks extends AbstractList<IResourcePack> implements RandomAccess {

    static final IResourcePack[] NONE = {};

    private volatile IResourcePack[] packs = NONE;

    /**
     * What {@code list} holds now, not to be written to. A mod may have put a list of another class in place of
     * vanilla's, and that one is copied.
     */
    public static IResourcePack[] snapshot(List<IResourcePack> list) {
        return list instanceof DomainPacks domain ? domain.packs : list.toArray(NONE);
    }

    @Override
    public IResourcePack get(int index) {
        return packs[index];
    }

    @Override
    public int size() {
        return packs.length;
    }

    @Override
    public IResourcePack set(int index, IResourcePack pack) {
        IResourcePack[] next = packs.clone();
        IResourcePack previous = next[index];
        next[index] = pack;
        packs = next;
        return previous;
    }

    @Override
    public void add(int index, IResourcePack pack) {
        packs = ArrayUtils.insert(index, packs, pack);
        modCount++;
    }

    @Override
    public IResourcePack remove(int index) {
        IResourcePack previous = packs[index];
        packs = ArrayUtils.remove(packs, index);
        modCount++;
        return previous;
    }

    // The inherited sort sets one entry at a time, which drops packs from the list until it is done
    @Override
    public void sort(Comparator<? super IResourcePack> order) {
        IResourcePack[] next = packs.clone();
        Arrays.sort(next, order);
        packs = next;
    }

}
