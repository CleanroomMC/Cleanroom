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

import com.cleanroommc.cleanroom.client.strata.LayerBand.Kind;
import com.cleanroommc.cleanroom.strata.source.PackOrder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class LayerBandTest {

    @TempDir Path dir;

    private static LayerBand band(Kind kind, List<String> enabled, List<String> available) {
        LayerBand band = new LayerBand(kind);
        enabled.forEach(name -> band.enabled.add(new LayerRow(band, name, name, Set.of(name))));
        available.forEach(name -> band.available.add(new LayerRow(band, name, name, Set.of(name))));
        List<LayerRow> all = new ArrayList<>(band.enabled);
        all.addAll(band.available);
        band.setDefaults(all);
        band.markSaved();
        return band;
    }

    private static LayerRow row(LayerBand band, String name) {
        return band.find(new LayerRow(band, name, name, Set.of()));
    }

    private static List<String> names(List<LayerRow> rows) {
        return rows.stream().map(row -> row.name).toList();
    }

    private static LayerBand withFixedRows(boolean server, String... packs) {
        LayerBand band = band(Kind.RESOURCE_PACKS, List.of(), List.of(packs));
        if (server) {
            band.enabled.add(fixed(band, "Server"));
        }
        band.enabled.add(fixed(band, "Default"));
        band.markSaved();
        return band;
    }

    private static LayerRow fixed(LayerBand band, String name) {
        LayerRow row = new LayerRow(band, name, name, Set.of());
        row.fixed = true;
        return row;
    }

    @Test
    void theFirstPackGoesAboveDefaultAndBelowTheServersPack() {
        LayerBand band = withFixedRows(false, "a");
        band.enable(row(band, "a"));
        assertThat(names(band.enabled)).containsExactly("a", "Default");

        LayerBand online = withFixedRows(true, "a");
        online.enable(row(online, "a"));
        assertThat(names(online.enabled)).containsExactly("Server", "a", "Default");
    }

    @Test
    void editsSurvivePacksThatComeAndGo() {
        LayerBand edited = band(Kind.STRATA_PACKS, List.of("a", "b", "c"), List.of("d"));
        edited.move(row(edited, "c"), row(edited, "a"), false);
        edited.disable(row(edited, "b"));

        // Another program removed "a" and added "new" below "b" and "off" below "d"
        LayerBand fresh = band(Kind.STRATA_PACKS, List.of("b", "new", "c"), List.of("d", "off"));
        fresh.carryOver(edited);

        assertThat(names(fresh.enabled)).containsExactly("new", "c");
        assertThat(names(fresh.available)).containsExactly("b", "d", "off");
        assertThat(fresh.changed()).isTrue();
        fresh.restore();
        assertThat(names(fresh.enabled)).containsExactly("b", "new", "c");
    }

    @Test
    void savingKeepsNamesItDoesNotOwn() throws IOException {
        PackOrder.write(this.dir, List.of("jei", "strata/gone", "strata/a"), Set.of("strata/alsogone"));
        LayerBand strata = band(Kind.STRATA_PACKS, List.of("strata/a", "strata/b"), List.of());
        LayerBand mods = band(Kind.MODS, List.of("jei"), List.of());
        strata.disable(row(strata, "strata/b"));

        LayerBand.writeOrder(this.dir, strata, mods);

        PackOrder written = PackOrder.read(this.dir);
        assertThat(written.order()).containsExactly("strata/gone", "jei");
        assertThat(written.disabled()).containsExactly("strata/alsogone", "strata/b");
    }

}
