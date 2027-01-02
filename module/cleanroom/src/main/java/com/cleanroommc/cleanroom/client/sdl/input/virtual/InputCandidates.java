/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.input.virtual;

import com.cleanroommc.vectra.api.list.objs.ObjList;

import java.util.Iterator;

/**
 * The candidate list for an input method.
 *
 * @param entries the candidates, in the input method's order
 * @param selected the index into {@code entries} the input method has highlighted, or -1 otherwise
 * @param horizontal whether the input method wants a horizontal or vertical list
 */
public record InputCandidates(ObjList<String> entries, int selected, boolean horizontal) implements Iterable<String> {

    public static final InputCandidates NONE = new InputCandidates(ObjList.of(), -1, false);

    public boolean active() {
        return !this.entries.isEmpty();
    }

    @Override
    public Iterator<String> iterator() {
        return this.entries.iterator();
    }

}
