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

import com.cleanroommc.cleanroom.boot.bedrock.FacetType;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.client.strata.StrataButton.Glyph;
import com.cleanroommc.cleanroom.client.ui.DropdownMenu;
import com.cleanroommc.cleanroom.client.ui.ScrollList;
import com.cleanroommc.cleanroom.client.ui.UiDraw;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import org.apache.commons.lang3.mutable.MutableBoolean;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.resources.I18n;
import org.lwjgl.input.Mouse;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The Mods tab. It lists the installed mods, with filters, sorting and favourites.
 */
final class StrataModsView extends StrataView<StrataModsView.RowEntry> {

    private static final int ROW_HEIGHT = 35;
    private static final MutableBoolean HIDE_LIBRARIES = new MutableBoolean(true);
    private static final MutableBoolean HIDE_CHILD_MODS = new MutableBoolean(true);
    private static final MutableBoolean CONFIGS_ONLY = new MutableBoolean(false);
    private static final MutableBoolean UPDATES_ONLY = new MutableBoolean(false);
    private static final MutableBoolean FAVOURITES_ONLY = new MutableBoolean(false);
    private static final Obj2ObjOrderedMap<FacetType<?>, MutableBoolean> FACET_FILTERS = Obj2ObjMap.linked();

    static {
        for (FacetType<?> facet : Facets.ALL) {
            if (!facet.hidden()) {
                FACET_FILTERS.put(facet, new MutableBoolean(false));
            }
        }
    }

    private static Sort sort = Sort.ALPHA_ASC;

    private @Nullable ModEntry selected;
    // Rows passing under the mouse don't offer their star
    private boolean wheeling;

    StrataModsView(StrataScreen screen) {
        super(screen);
    }

    private static boolean passesFilters(ModEntry mod, @Nullable LayerRow layer) {
        if (CONFIGS_ONLY.booleanValue() && !mod.hasConfig()
                || HIDE_LIBRARIES.booleanValue() && mod.type() == ModEntry.Type.LIBRARY
                || HIDE_CHILD_MODS.booleanValue() && mod.type() == ModEntry.Type.CHILD
                || FAVOURITES_ONLY.booleanValue() && !ModCatalog.isFavourite(mod.id())) {
            return false;
        }
        if (UPDATES_ONLY.booleanValue()) {
            ModEntry.Update update = mod.update();
            if (update == null || !update.updatable()) {
                return false;
            }
        }
        boolean anyFacet = false;
        for (MutableBoolean active : FACET_FILTERS.asMap().values()) {
            if (active.booleanValue()) {
                anyFacet = true;
                break;
            }
        }
        if (!anyFacet) {
            return true;
        }
        List<FacetType<?>> pills = StrataDetailsPane.facetPills(mod, layer);
        for (Map.Entry<FacetType<?>, MutableBoolean> entry : FACET_FILTERS.asMap().entrySet()) {
            if (entry.getValue().booleanValue() && !pills.contains(entry.getKey())) {
                return false;
            }
        }
        return true;
    }

    @Override
    void init(int left, int top, int width, int height) {
        this.list = new ScrollList<>(this.screen.mc, left, top, width, height, ROW_HEIGHT) {

            @Override
            public void handleMouseInput() {
                StrataModsView.this.wheeling = Mouse.getEventDWheel() != 0;
                super.handleMouseInput();
            }

        };
        this.list.setScrollBar(5, 8);
        this.list.setEmptyText("cleanroom.gui.no_mods");
    }

    @Override
    void refresh() {
        String needle = this.query.toLowerCase(Locale.ENGLISH);
        this.list.replaceEntries(ModCatalog.all()
                        .stream()
                        .filter(mod -> this.query.startsWith("@")
                                ? ModCatalog.matchesFilter(this.query, mod)
                                : passesFilters(mod, this.screen.layers().rowOf(mod))
                                        && (mod.name().toLowerCase(Locale.ENGLISH).contains(needle)
                                                || mod.id().toLowerCase(Locale.ENGLISH).contains(needle)))
                        .sorted(this.order())
                        .map(RowEntry::new)
                        .toList());
        if (this.selected == null && !this.list.children().isEmpty()) {
            this.selected = this.list.children().getFirst().mod;
        }
        this.syncListSelection();
    }

    @Override
    String suggest(String typed) {
        String lower = typed.toLowerCase(Locale.ENGLISH);
        if (!typed.startsWith("@")) {
            return ModCatalog.all()
                    .stream()
                    .filter(mod -> passesFilters(mod, this.screen.layers().rowOf(mod)))
                    .map(ModEntry::name)
                    .filter(name -> name.toLowerCase(Locale.ENGLISH).startsWith(lower))
                    .min(Comparator.naturalOrder())
                    .map(name -> name.substring(typed.length()))
                    .orElse("");
        }
        if (typed.indexOf(':') >= 0) {
            return "";
        }
        return ModCatalog.SEARCH_FILTERS
                .keySet()
                .stream()
                .filter(filter -> filter.startsWith(lower.substring(1)))
                .min(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()))
                .map(filter -> filter.substring(typed.length() - 1) + ":")
                .orElse("");
    }

    @Override
    void step(int direction) {
        RowEntry next = StrataScreen.stepIn(this.list.children(), this.list.getSelected(), direction);
        if (next != null) {
            this.select(next.mod);
            this.scrollToSelection();
        }
    }

    @Override
    void scrollToSelection() {
        RowEntry entry = this.list.getSelected();
        if (entry != null) {
            this.list.centerScrollOn(entry);
        }
    }

    @Override
    DropdownMenu optionsMenu() {
        Function<Boolean, Boolean> refresh = _ -> {
            this.screen.refreshList();
            return false;
        };
        DropdownMenu.Builder sorts = DropdownMenu.builder(this.screen)
                .setMinItemSize(80, 16)
                .setAlignment(DropdownMenu.Alignment.END_TOP);
        for (Sort option : Sort.values()) {
            sorts.addItem(I18n.format(option.key), () -> {
                sort = option;
                this.refresh();
            });
        }
        DropdownMenu.Builder filters = DropdownMenu.builder(this.screen)
                .setMinItemSize(80, 16)
                .setAlignment(DropdownMenu.Alignment.END_TOP)
                .addCheckbox(I18n.format("cleanroom.gui.filters.configs_only"), CONFIGS_ONLY, refresh)
                .addCheckbox(I18n.format("cleanroom.gui.filters.updates_only"), UPDATES_ONLY, refresh)
                .addCheckbox(I18n.format("cleanroom.gui.filters.favourites"), FAVOURITES_ONLY, refresh);
        DropdownMenu.Builder facets = DropdownMenu.builder(this.screen)
                .setMinItemSize(90, 16)
                .setAlignment(DropdownMenu.Alignment.END_TOP);
        for (Map.Entry<FacetType<?>, MutableBoolean> entry : FACET_FILTERS.asMap().entrySet()) {
            facets.addCheckbox(entry.getKey().displayName(), entry.getValue(), refresh);
        }
        return DropdownMenu.builder(this.screen)
                .setMinItemSize(110, 16)
                .setAlignment(DropdownMenu.Alignment.BELOW_RIGHT)
                .addMenu(I18n.format("cleanroom.gui.filters"), filters)
                .addMenu("Facets", facets)
                .addMenu(I18n.format("cleanroom.gui.sort"), sorts)
                .addCheckbox(I18n.format("cleanroom.gui.hide_libraries"), HIDE_LIBRARIES, refresh)
                .addCheckbox(I18n.format("cleanroom.gui.hide_child_mods"), HIDE_CHILD_MODS, refresh)
                .build();
    }

    @Nullable
    ModEntry selected() {
        return this.selected;
    }

    void setSelected(ModEntry mod) {
        this.selected = mod;
        this.syncListSelection();
    }

    private Comparator<ModEntry> order() {
        Comparator<ModEntry> byName = Comparator.comparing(ModEntry::name, String.CASE_INSENSITIVE_ORDER);
        return switch (sort) {
            case ALPHA_ASC -> byName;
            case ALPHA_DESC -> byName.reversed();
            case FAVOURITES ->
                    Comparator.<ModEntry, Boolean>comparing(mod -> !ModCatalog.isFavourite(mod.id()))
                            .thenComparing(byName);
            case PRIORITY ->
                    Comparator.<ModEntry>comparingInt(mod -> {
                        LayerRow row = this.screen.layers().rowOf(mod);
                        return row == null ? Integer.MAX_VALUE : row.rank();
                    }).thenComparing(byName);
        };
    }

    private void select(ModEntry mod) {
        this.setSelected(mod);
        this.screen.refreshDetails();
    }

    private void syncListSelection() {
        this.list.setSelected(this.list
                        .children()
                        .stream()
                        .filter(entry -> entry.mod == this.selected)
                        .findFirst()
                        .orElse(null));
    }

    private enum Sort {

        ALPHA_ASC("cleanroom.gui.sort.alphabetically"),
        ALPHA_DESC("cleanroom.gui.sort.alphabetically_reverse"),
        FAVOURITES("cleanroom.gui.sort.favourites_first"),
        PRIORITY("cleanroom.strata.sort.priority");

        private final String key;

        Sort(String key) {
            this.key = key;
        }

    }

    final class RowEntry implements ScrollList.Entry {

        private static final int STAR_SIZE = 12;

        private final ModEntry mod;

        RowEntry(ModEntry mod) {
            this.mod = mod;
            ModCatalog.loadItemIcon(mod);
        }

        @Override
        public void drawEntry(int slot, int left, int top, int rowWidth, int rowHeight, int mouseX, int mouseY,
                boolean hovered, float partialTicks) {
            StrataScreen screen = StrataModsView.this.screen;
            FontRenderer font = screen.font();
            boolean selected = StrataModsView.this.selected == this.mod;
            int right = left + rowWidth;
            int bottom = top + rowHeight;
            if (selected) {
                StrataTheme.drawPanel(left, top, right, bottom, StrataTheme.ACCENT_MODS_TINT, StrataTheme.withAlpha(
                                StrataTheme.ACCENT_MODS, 150));
                StrataTheme.drawAccentBar(left + 1, top + 1, bottom - 1, 3, StrataTheme.ACCENT_MODS);
            } else if (hovered) {
                StrataTheme.drawPanel(left, top, right, bottom, StrataTheme.SURFACE_CARD_HOVER,
                        StrataTheme.BORDER_SUBTLE);
            }
            screen.drawModIcon(this.mod, left + 7, top + (rowHeight - 16) / 2, 16);

            int reserved = 6;
            String rank = this.rank();
            if (rank != null) {
                int rankWidth = font.getStringWidth(rank);
                font.drawString(rank, right - reserved - rankWidth, top + (rowHeight - 8) / 2, StrataTheme.TEXT_DIM);
                reserved += rankWidth + 5;
            }
            boolean favourite = ModCatalog.isFavourite(this.mod.id());
            if (favourite || hovered && this.canFavourite() && !StrataModsView.this.wheeling) {
                boolean over = this.isOverStar(right, top, mouseX, mouseY);
                (favourite ? Glyph.STAR : Glyph.STAR_OUTLINE).draw(right - reserved - 4, top + rowHeight / 2,
                        favourite
                                ? StrataTheme.ACCENT_RESOURCES
                                : (over ? StrataTheme.TEXT_PRIMARY : StrataTheme.TEXT_DIM));
                if (over) {
                    screen.setTooltip(I18n.format(favourite
                                    ? "cleanroom.gui.remove_favourite"
                                    : "cleanroom.gui.favourite"));
                }
                reserved += 14;
            }
            ModEntry.Update update = this.mod.update();
            if (update != null) {
                StrataTheme.drawUpdateIcon(screen.mc, update.status(), right - reserved - 8, top + (rowHeight - 8) / 2);
                reserved += 12;
            }

            int textWidth = Math.max(16, rowWidth - 28 - reserved);
            int nameColor = switch (this.mod.type()) {
                case LIBRARY -> StrataTheme.TEXT_MUTED;
                case CHILD -> 0xFF7CD4E8;
                case DEFAULT -> StrataTheme.TEXT_PRIMARY;
            };
            font.drawStringWithShadow(screen.trim(this.mod.name(), textWidth), left + 28, top + 4, nameColor);
            int subX = left + 28;
            int subRight = subX + textWidth;
            for (FacetType<?> pill : StrataDetailsPane.facetPills(this.mod, screen.layers().rowOf(this.mod))) {
                int pillWidth = StrataTheme.pillWidth(font, pill.displayName());
                if (subX + pillWidth > subRight) {
                    break;
                }
                subX += StrataTheme.drawAccentPill(font, pill.displayName(), subX, top + 15, pill.displayColor()) + 3;
            }
            int remaining = subRight - subX;
            if (remaining > 12) {
                font.drawString(screen.trim(this.mod.version(), remaining), subX, top + 17, StrataTheme.TEXT_DIM);
            }
        }

        @Override
        public boolean mousePressed(int slot, int mouseX, int mouseY, int button, int relativeX, int relativeY) {
            StrataModsView view = StrataModsView.this;
            if (button == 1) {
                this.contextMenu().toggle(mouseX, mouseY);
                return true;
            }
            if (button != 0) {
                return false;
            }
            if (this.canFavourite()
                    && this.isOverStar(view.list.getListRight(), view.list.getRowTop(slot), mouseX, mouseY)) {
                ModCatalog.toggleFavourite(this.mod.id());
                view.screen.playClick();
                view.refresh();
            } else {
                view.select(this.mod);
            }
            return true;
        }

        /**
         * @return the place of the mod's layer, which only the priority order shows
         */
        private @Nullable String rank() {
            LayerRow row = sort == Sort.PRIORITY ? StrataModsView.this.screen.layers().rowOf(this.mod) : null;
            return row == null ? null : "#" + row.rank();
        }

        private boolean canFavourite() {
            return this.mod.type() != ModEntry.Type.CHILD;
        }

        private boolean isOverStar(int right, int top, int mouseX, int mouseY) {
            String rank = this.rank();
            int rankWidth = rank == null ? 0 : StrataModsView.this.screen.font().getStringWidth(rank) + 5;
            return UiDraw.isMouseWithin(right - 10 - rankWidth - STAR_SIZE / 2, top + (ROW_HEIGHT - 4 - STAR_SIZE) / 2,
                    STAR_SIZE, STAR_SIZE, mouseX, mouseY);
        }

        private DropdownMenu contextMenu() {
            DropdownMenu.Builder menu = DropdownMenu.builder(StrataModsView.this.screen)
                    .setMinItemSize(90, 16)
                    .setAlignment(DropdownMenu.Alignment.BELOW_LEFT);
            this.addSearch(menu, "cleanroom.gui.show_dependencies", "dependencies");
            this.addSearch(menu, "cleanroom.gui.show_dependents", "dependents");
            if (this.mod.type() == ModEntry.Type.CHILD) {
                this.addSearch(menu, "cleanroom.gui.show_parent_mod", "parentmod");
            } else if (!this.mod.childIds().isEmpty()) {
                this.addSearch(menu, "cleanroom.gui.show_child_mods", "childmods");
            }
            return menu.build();
        }

        private void addSearch(DropdownMenu.Builder menu, String key, String filter) {
            menu.addItem(I18n.format(key), () -> StrataModsView.this.screen.search("@" + filter + ":" + this.mod.id()));
        }

    }

}
