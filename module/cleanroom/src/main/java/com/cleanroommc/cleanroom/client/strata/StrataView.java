/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.strata;

import com.cleanroommc.cleanroom.client.ui.DropdownMenu;
import com.cleanroommc.cleanroom.client.ui.ScrollList;

/**
 * What one tab of {@link StrataScreen} lists. It outlives resizes, so it keeps the search and the selection.
 */
abstract class StrataView<E extends ScrollList.Entry> {

    final StrataScreen screen;

    ScrollList<E> list;
    String query = "";

    StrataView(StrataScreen screen) {
        this.screen = screen;
    }

    /**
     * Lays the view out in the left pane.
     */
    abstract void init(int left, int top, int width, int height);

    /**
     * Lists what the query and the filters let through.
     */
    abstract void refresh();

    /**
     * @param typed not empty
     * @return the rest of what the player seems to be typing
     */
    abstract String suggest(String typed);

    /**
     * Selects the row above or below the selected one.
     */
    abstract void step(int direction);

    abstract void scrollToSelection();

    abstract DropdownMenu optionsMenu();

}
