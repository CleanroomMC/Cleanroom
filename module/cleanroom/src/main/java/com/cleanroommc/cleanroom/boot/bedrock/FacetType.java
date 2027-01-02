/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.util.Keyed;

/**
 * A kind of facet a {@link SourceDigestService} attaches to a source. Ids are namespaced, such as
 * {@code cleanroom:assets}.
 *
 * @param marshal      how the persisted index stores the facet
 * @param displayName  the label shown in the mod list and details pane
 * @param displayColor the ARGB accent colour used for its pill
 * @param hidden       whether to hide the facet from the mod list and its filters
 */
public record FacetType<T>(String id, Marshal<T> marshal, String displayName, int displayColor, boolean hidden)
        implements Keyed {

    public FacetType(String id, Marshal<T> marshal) {
        this(id, marshal, id, 0xFF8FC1FF, true);
    }

    public FacetType(String id, Marshal<T> marshal, String displayName, int displayColor) {
        this(id, marshal, displayName, displayColor, false);
    }

}
