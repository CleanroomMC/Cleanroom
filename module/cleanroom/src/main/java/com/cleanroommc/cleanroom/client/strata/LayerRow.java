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

import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumMetadata;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.ResourcePackRepository;
import net.minecraft.util.text.TextFormatting;

import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * One pack or mod in a {@link LayerBand}.
 */
final class LayerRow {

    static final int COMPATIBLE_FORMAT = 3;

    final LayerBand band;
    /**
     * What {@code order.json} or the resource pack list calls it.
     */
    final String name;
    final String title;
    /**
     * Every name {@code order.json} may use for it.
     */
    final Set<String> ids;

    String subtitle = "";
    String summary = "";
    String description = "";
    String badge = "";
    int format = COMPATIBLE_FORMAT;
    /**
     * Always enabled, at an end of its band.
     */
    boolean fixed;
    @Nullable Consumer<TextureManager> icon;
    @Nullable Stratum stratum;
    @Nullable StratumMetadata metadata;
    @Nullable ModEntry mod;
    ResourcePackRepository.@Nullable Entry pack;
    /**
     * Where it sat before it was disabled, so enabling it again puts it back.
     */
    int savedIndex = -1;
    @Nullable LayerRow savedAfter;

    LayerRow(LayerBand band, String name, String title, Set<String> ids) {
        this.band = band;
        this.name = name;
        this.title = title;
        this.ids = ids;
    }

    boolean compatible() {
        return this.format == COMPATIBLE_FORMAT;
    }

    boolean enabled() {
        return this.band.enabled.contains(this);
    }

    /**
     * @return its place in the band counted from the top, starting at 1
     */
    int rank() {
        return this.band.enabled.indexOf(this) + 1;
    }

    /**
     * @param needle lower case
     */
    boolean matches(String needle) {
        return needle.isEmpty()
                || TextFormatting.getTextWithoutFormattingCodes(this.title).toLowerCase(Locale.ROOT).contains(needle)
                || this.ids.stream().anyMatch(id -> id.toLowerCase(Locale.ROOT).contains(needle));
    }

    void clearSavedPosition() {
        this.savedIndex = -1;
        this.savedAfter = null;
    }

}
