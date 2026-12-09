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

import com.cleanroommc.cleanroom.strata.source.PackOrder;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.apache.commons.lang3.mutable.MutableBoolean;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.resources.I18n;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The rows of one band, highest layer first, with the player's unsaved edits.
 */
final class LayerBand {

    final Kind kind;
    final List<LayerRow> enabled = new ArrayList<>();
    final List<LayerRow> available = new ArrayList<>();

    private List<LayerRow> savedEnabled = List.of();
    private List<LayerRow> savedAvailable = List.of();
    private List<LayerRow> defaults = List.of();

    LayerBand(Kind kind) {
        this.kind = kind;
    }

    /**
     * Writes the edits of both bands into {@code dir}'s {@code order.json}. Names neither band owns stay in the file, as
     * does everything of an unchanged band.
     */
    static void writeOrder(Path dir, LayerBand strata, LayerBand mods) throws IOException {
        PackOrder existing = PackOrder.read(dir);
        List<String> order = new ArrayList<>();
        Set<String> disabled = new LinkedHashSet<>();
        for (String name : existing.order()) {
            if (!strata.owns(name) && !mods.owns(name)) {
                order.add(name);
            }
        }
        for (String name : existing.disabled()) {
            if (!strata.owns(name)) {
                disabled.add(name);
            }
        }

        if (!mods.changed()) {
            existing.order().stream().filter(mods::owns).forEach(order::add);
        } else if (!mods.enabled.equals(mods.defaults)) {
            mods.enabled.reversed().forEach(row -> order.add(row.name));
        }

        if (!strata.changed()) {
            existing.order().stream().filter(strata::owns).forEach(order::add);
            existing.disabled().stream().filter(strata::owns).forEach(disabled::add);
        } else {
            if (!strata.enabled.equals(strata.defaults.stream().filter(strata.enabled::contains).toList())) {
                strata.enabled.reversed().forEach(row -> order.add(row.name));
            }
            strata.available.forEach(row -> disabled.add(row.name));
        }
        PackOrder.write(dir, order, disabled);
    }

    private static List<LayerRow> take(List<LayerRow> rows, Obj2ObjMap<Key, LayerRow> fresh) {
        List<LayerRow> taken = new ArrayList<>();
        for (LayerRow row : rows) {
            LayerRow current = fresh.remove(Key.of(row));
            if (current != null) {
                taken.add(current);
            }
        }
        return taken;
    }

    private static void addNew(List<LayerRow> rows, List<LayerRow> read, Obj2ObjMap<Key, LayerRow> untaken) {
        for (int i = 0; i < read.size(); i++) {
            LayerRow row = read.get(i);
            if (!untaken.containsKey(Key.of(row))) {
                continue;
            }
            int above = i - 1;
            while (above >= 0 && !rows.contains(read.get(above))) {
                above--;
            }
            rows.add(above < 0 ? 0 : rows.indexOf(read.get(above)) + 1, row);
        }
    }

    /**
     * Makes the current rows the ones {@link #restore} goes back to.
     */
    void markSaved() {
        this.savedEnabled = List.copyOf(this.enabled);
        this.savedAvailable = List.copyOf(this.available);
        this.clearSavedPositions();
    }

    /**
     * @param defaults every row in the order it has without an {@code order.json}
     */
    void setDefaults(List<LayerRow> defaults) {
        this.defaults = List.copyOf(defaults);
    }

    void restore() {
        this.replace(this.savedEnabled, this.savedAvailable);
        this.clearSavedPositions();
    }

    void resetToDefaults() {
        this.replace(this.defaults, List.of());
        this.clearSavedPositions();
    }

    boolean changed() {
        return !this.enabled.equals(this.savedEnabled) || !this.available.equals(this.savedAvailable);
    }

    int size() {
        return this.enabled.size() + this.available.size();
    }

    boolean owns(String name) {
        return this.enabled.stream().anyMatch(row -> row.ids.contains(name))
                || this.available.stream().anyMatch(row -> row.ids.contains(name));
    }

    /**
     * @param row a row of another reading of this band
     */
    @Nullable
    LayerRow find(LayerRow row) {
        Key key = Key.of(row);
        return Stream.concat(this.enabled.stream(), this.available.stream())
                .filter(candidate -> Key.of(candidate).equals(key))
                .findFirst()
                .orElse(null);
    }

    /**
     * @param needle rows that don't match it are skipped, lower case
     * @return the row {@code row} can swap places with, or null at an end
     */
    @Nullable
    LayerRow neighbour(LayerRow row, int direction, String needle) {
        int index = this.enabled.indexOf(row);
        if (row.fixed || index < 0) {
            return null;
        }
        for (int i = index + direction; i >= 0 && i < this.enabled.size(); i += direction) {
            LayerRow other = this.enabled.get(i);
            if (other.fixed) {
                return null;
            }
            if (other.matches(needle)) {
                return other;
            }
        }
        return null;
    }

    void move(LayerRow row, LayerRow target, boolean after) {
        if (row == target || row.fixed || target.fixed || !target.enabled() || !this.enabled.remove(row)) {
            return;
        }
        int index = this.enabled.indexOf(target);
        this.enabled.add(after ? index + 1 : index, row);
    }

    /**
     * Enables a row where it was last disabled, or else on top.
     */
    void enable(LayerRow row) {
        if (!this.available.remove(row)) {
            return;
        }
        int max = this.enabled.size();
        if (max > 0 && this.enabled.getLast().fixed) {
            max--;
        }
        int min = max > 0 && this.enabled.getFirst().fixed ? 1 : 0;
        int after = row.savedAfter == null ? -1 : this.enabled.indexOf(row.savedAfter);
        this.enabled.add(Math.clamp(after >= 0 ? after + 1 : row.savedIndex, min, max), row);
        row.clearSavedPosition();
    }

    void disable(LayerRow row) {
        int index = this.enabled.indexOf(row);
        if (index < 0 || row.fixed || this.kind == Kind.MODS) {
            return;
        }
        row.savedIndex = index;
        row.savedAfter = index > 0 ? this.enabled.get(index - 1) : null;
        this.enabled.remove(index);
        this.available.addFirst(row);
    }

    /**
     * Repeats another band's unsaved edits on this one, which was read from disk again. Rows that are gone are dropped,
     * and new ones keep the place they were read at.
     */
    void carryOver(LayerBand edited) {
        if (!edited.changed()) {
            return;
        }
        Obj2ObjMap<Key, LayerRow> fresh = Obj2ObjMap.create();
        this.savedEnabled.forEach(row -> fresh.put(Key.of(row), row));
        this.savedAvailable.forEach(row -> fresh.put(Key.of(row), row));
        List<LayerRow> enabled = take(edited.enabled, fresh);
        List<LayerRow> available = take(edited.available, fresh);
        addNew(enabled, this.savedEnabled, fresh);
        addNew(available, this.savedAvailable, fresh);
        this.replace(enabled, available);
    }

    private void replace(List<LayerRow> enabled, List<LayerRow> available) {
        this.enabled.clear();
        this.enabled.addAll(enabled);
        this.available.clear();
        this.available.addAll(available);
    }

    private void clearSavedPositions() {
        this.enabled.forEach(LayerRow::clearSavedPosition);
        this.available.forEach(LayerRow::clearSavedPosition);
    }

    enum Kind {

        STRATA_PACKS(StrataTheme.ACCENT_STRATA, "strata", "strata", "strata"),
        RESOURCE_PACKS(StrataTheme.ACCENT_RESOURCES, "resource", "resource_packs", "resources"),
        MODS(StrataTheme.ACCENT_MODS, "mod", "mods", "mods");

        final int accent;
        final String titleKey;
        final String priorityKey;
        final String taglineKey;
        final String filterKey;
        final MutableBoolean filter = new MutableBoolean(true);

        private final String pillKey;

        Kind(int accent, String pill, String tab, String tier) {
            this.accent = accent;
            this.pillKey = "cleanroom.strata.pill." + pill;
            this.titleKey = "cleanroom.packs.tab." + tab;
            this.priorityKey = "cleanroom.strata.tier." + tier + ".priority";
            this.taglineKey = "cleanroom.strata.tier." + tier + ".tagline";
            this.filterKey = "cleanroom.strata.filter." + tier;
        }

        String pillLabel() {
            return I18n.format(this.pillKey);
        }

        boolean isVisible() {
            return this.filter.booleanValue();
        }

    }

    /**
     * Tells a resource pack folder called "Default" from the fixed row of that name.
     */
    private record Key(String name, boolean fixed) implements Named {

        static Key of(LayerRow row) {
            return new Key(row.name, row.fixed);
        }

    }

}
