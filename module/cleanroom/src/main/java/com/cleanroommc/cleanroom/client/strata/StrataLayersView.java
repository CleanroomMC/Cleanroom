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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.client.strata.LayerBand.Kind;
import com.cleanroommc.cleanroom.client.strata.StrataButton.Glyph;
import com.cleanroommc.cleanroom.client.ui.DropdownMenu;
import com.cleanroommc.cleanroom.client.ui.ScrollList;
import com.cleanroommc.cleanroom.client.ui.UiDraw;
import com.cleanroommc.cleanroom.strata.source.PackOrder;
import com.cleanroommc.cleanroom.strata.source.Strata;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumMetadata;
import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.JsonParseException;
import org.apache.commons.io.function.IOSupplier;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.ResourcePackRepository;
import net.minecraft.client.resources.data.PackMetadataSection;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.TextFormatting;
import org.lwjgl.input.Mouse;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The Strata tab. It stacks strata packs, resource packs and mods, and holds the edits to their order until the screen
 * applies them.
 */
final class StrataLayersView extends StrataView<ScrollList.Entry> {

    private static final int ROW_HEIGHT = 35;
    private static final int ENABLE_SIZE = 13;
    private static final int CONTROL_SIZE = 11;
    // The middle of a row's controls, from its top
    private static final int CONTROL_CENTER = 9;

    private final Map<Kind, LayerBand> bands = new EnumMap<>(Kind.class);
    private final Map<String, LayerRow> rowsByModId = new HashMap<>();
    private final Set<String> collapsedSections = new HashSet<>();
    private final List<PackIcon> icons = new ArrayList<>();

    private List<String> banner = List.of();
    private int bannerTop;
    private @Nullable LayerRow selected;
    private @Nullable LayerRow dragged;
    private @Nullable LayerRow dropTarget;
    private boolean dropAfter;
    private int overviewLeft;
    private int overviewTop;
    private int overviewWidth;
    private int overviewRowHeight;

    StrataLayersView(StrataScreen screen) {
        super(screen);
        for (Kind kind : Kind.values()) {
            this.bands.put(kind, new LayerBand(kind));
        }
    }

    /**
     * @return whether the mouse is on the enable button of the disabled row with this right edge and top
     */
    static boolean isOverEnable(int rowRight, int rowTop, int mouseX, int mouseY) {
        return UiDraw.isMouseWithin(enableLeft(rowRight), enableTop(rowTop), ENABLE_SIZE, ENABLE_SIZE, mouseX, mouseY);
    }

    /**
     * @return for example {@code thermalfoundation [2.6,)}, separated by commas
     */
    static String describe(List<Dependency> relations) {
        List<String> names = new ArrayList<>();
        for (Dependency relation : relations) {
            names.add(relation.range().isBlank() ? relation.id() : relation.id() + " " + relation.range());
        }
        return String.join(", ", names);
    }

    private static int enableLeft(int rowRight) {
        return rowRight - ENABLE_SIZE - 4;
    }

    private static int enableTop(int rowTop) {
        // A list draws its rows 4 shorter than their slots
        return rowTop + (ROW_HEIGHT - 4 - ENABLE_SIZE) / 2;
    }

    private static LayerRow resourcePackRow(LayerBand band, ResourcePackRepository.Entry entry) {
        String name = entry.getResourcePackName();
        LayerRow row = new LayerRow(band, name, name, Set.of(name));
        row.pack = entry;
        row.format = entry.getPackFormat();
        row.subtitle = "resourcepacks/" + name;
        row.summary = entry.getTexturePackDescription();
        row.description = row.summary;
        row.badge = I18n.format("cleanroom.packs.format", row.format);
        row.icon = entry::bindTexturePackIcon;
        return row;
    }

    @Override
    void init(int left, int top, int width, int height) {
        Minecraft mc = this.screen.mc;
        this.bannerTop = top;
        // A server sends its own data, so a client's packs only change its assets
        this.banner = mc.world != null && !mc.isIntegratedServerRunning()
                ? this.screen.font().listFormattedStringToWidth(I18n.format("cleanroom.strata.multiplayer"), width - 12)
                : List.of();
        int bannerHeight = this.banner.isEmpty() ? 0 : this.banner.size() * 10 + 10;
        this.list = new ScrollList<>(mc, left, top + bannerHeight, width, height - bannerHeight, ROW_HEIGHT);
        this.list.setScrollBar(5, 8);
        this.list.setEmptyText("cleanroom.packs.empty");
    }

    @Override
    void refresh() {
        String needle = this.needle();
        List<ScrollList.Entry> entries = new ArrayList<>();
        List<ScrollList.Entry> inactive = new ArrayList<>();
        for (LayerBand band : this.bands.values()) {
            if (!band.kind.isVisible()) {
                continue;
            }
            List<RowEntry> active = this.entries(band.enabled, needle);
            if (!active.isEmpty()) {
                String key = band.kind.name();
                entries.add(this.divider(key, I18n.format(band.kind.titleKey) + " (" + active.size() + ")",
                        band.kind.accent));
                if (!this.collapsedSections.contains(key)) {
                    entries.addAll(active);
                }
            }
            inactive.addAll(this.entries(band.available, needle));
        }
        if (!inactive.isEmpty()) {
            String key = "INACTIVE";
            entries.add(this.divider(key, I18n.format("cleanroom.strata.inactive_header", inactive.size()),
                    StrataTheme.TEXT_MUTED));
            if (!this.collapsedSections.contains(key)) {
                entries.addAll(inactive);
            }
        }
        this.list.replaceEntries(entries);
    }

    @Override
    String suggest(String typed) {
        return "";
    }

    @Override
    void step(int direction) {
        List<LayerRow> rows = this.list
                .children()
                .stream()
                .filter(RowEntry.class::isInstance)
                .map(entry -> ((RowEntry) entry).row)
                .toList();
        LayerRow next = StrataScreen.stepIn(rows, this.selected, direction);
        if (next != null) {
            this.select(next);
            this.scrollToSelection();
        }
    }

    @Override
    void scrollToSelection() {
        for (ScrollList.Entry entry : this.list.children()) {
            if (entry instanceof RowEntry row && row.row == this.selected) {
                this.list.centerScrollOn(entry);
                return;
            }
        }
    }

    @Override
    DropdownMenu optionsMenu() {
        Function<Boolean, Boolean> refresh = _ -> {
            this.refresh();
            return false;
        };
        DropdownMenu.Builder builder = DropdownMenu.builder(this.screen)
                .setMinItemSize(130, 16)
                .setAlignment(DropdownMenu.Alignment.BELOW_RIGHT);
        for (Kind kind : Kind.values()) {
            builder.addCheckbox(I18n.format(kind.filterKey), kind.filter, refresh);
        }
        return builder.addItem(I18n.format("cleanroom.strata.reset.strata"), () -> this.resetBand(Kind.STRATA_PACKS))
                .addItem(I18n.format("cleanroom.strata.reset.mods"), () -> this.resetBand(Kind.MODS))
                .addItem(I18n.format("cleanroom.strata.rescan"), this.screen::rescan)
                .addItem(I18n.format("cleanroom.strata.open_strata_folder"),
                        () -> this.screen.openFolder(Kind.STRATA_PACKS))
                .addItem(I18n.format("cleanroom.strata.open_resource_folder"),
                        () -> this.screen.openFolder(Kind.RESOURCE_PACKS))
                .addItem(I18n.format("cleanroom.gui.open_mods_folder"), () -> this.screen.openFolder(Kind.MODS))
                .build();
    }

    Collection<LayerBand> bands() {
        return this.bands.values();
    }

    int changedBands() {
        return (int) this.bands.values().stream().filter(LayerBand::changed).count();
    }

    @Nullable
    LayerRow selected() {
        return this.selected;
    }

    /**
     * @return the row of the source a mod comes from, or null when that has no assets or data
     */
    @Nullable
    LayerRow rowOf(ModEntry mod) {
        return this.rowsByModId.get(mod.id().toLowerCase(Locale.ROOT));
    }

    void select(LayerRow row) {
        this.selected = row;
        if (row.mod != null) {
            this.screen.mods().setSelected(row.mod);
        }
        this.screen.refreshDetails();
    }

    void moveSelected(int direction) {
        if (this.selected != null) {
            this.move(this.selected, direction);
        }
    }

    @Nullable
    LayerRow neighbour(LayerRow row, int direction) {
        return row.band.neighbour(row, direction, this.needle());
    }

    void toggleSelected() {
        if (this.selected == null) {
            return;
        }
        if (this.selected.enabled()) {
            this.disable(this.selected);
        } else {
            this.screen.requestEnable(this.selected);
        }
    }

    void enable(LayerRow row) {
        row.band.enable(row);
        this.screen.layersChanged();
    }

    void discard() {
        this.bands.values().forEach(LayerBand::restore);
        this.screen.layersChanged();
    }

    /**
     * Frees the icon textures. An icon comes back when it is next drawn.
     */
    void releaseTextures() {
        this.icons.forEach(icon -> icon.release(this.screen.mc.getTextureManager()));
    }

    void cancelDrag() {
        this.dragged = null;
        this.dropTarget = null;
    }

    void dropDragged() {
        LayerRow row = this.dragged;
        LayerRow target = this.dropTarget;
        this.cancelDrag();
        if (row != null && target != null) {
            row.band.move(row, target, this.dropAfter);
            this.screen.layersChanged();
        }
    }

    void updateDrag(int mouseX, int mouseY) {
        if (this.dragged == null) {
            return;
        }
        if (!Mouse.isButtonDown(0)) {
            this.dropDragged();
            return;
        }
        if (mouseY < this.list.top + 10) {
            this.list.setAmountScrolled(this.list.getAmountScrolled() - 4);
        } else if (mouseY > this.list.bottom - 10) {
            this.list.setAmountScrolled(this.list.getAmountScrolled() + 4);
        }
        int slot = this.list.slotAt(MathHelper.clamp(mouseX, this.list.left + 4, this.list.right - 10),
                MathHelper.clamp(mouseY, this.list.top + 1, this.list.bottom - 1));
        this.dropTarget = null;
        if (slot >= 0
                && this.list.getListEntry(slot) instanceof RowEntry entry
                && entry.row != this.dragged
                && entry.row.band == this.dragged.band
                && entry.row.enabled()
                && !entry.row.fixed) {
            this.dropTarget = entry.row;
            this.dropAfter = mouseY >= this.list.getRowTop(slot) + ROW_HEIGHT / 2;
        }
    }

    void draw(int mouseX, int mouseY, float partialTicks) {
        this.list.drawScreen(mouseX, mouseY, partialTicks);
        if (this.banner.isEmpty()) {
            return;
        }
        int bottom = this.bannerTop + this.banner.size() * 10 + 5;
        StrataTheme.drawPanel(this.list.left, this.bannerTop, this.list.right, bottom, StrataTheme.withAlpha(
                        StrataTheme.ACCENT_RESOURCES, 38),
                StrataTheme.withAlpha(StrataTheme.ACCENT_RESOURCES, 150));
        int y = this.bannerTop + 3;
        for (String line : this.banner) {
            this.screen.font().drawString(line, this.list.left + 6, y, StrataTheme.ACCENT_RESOURCES);
            y += 10;
        }
    }

    /**
     * Draws the three bands and what they override, which the details pane shows while nothing is selected.
     */
    void drawOverview(int left, int top, int width, int bottom, boolean compact, int mouseX, int mouseY) {
        FontRenderer font = this.screen.font();
        int y = top + (compact ? 10 : 18);
        String heading = TextFormatting.BOLD + StrataScreen.Tab.STRATA.label();
        this.screen.drawHeading(heading, left, y, width);
        y += 20;
        Gui.drawRect(left, y, left + Math.min(font.getStringWidth(heading) * 2, width), y + 2,
                StrataTheme.ACCENT_STRATA);
        y += 8;
        for (String line : font.listFormattedStringToWidth(I18n.format("cleanroom.strata.overview.strata"), width)) {
            if (y + 10 > bottom - 96) {
                break;
            }
            font.drawStringWithShadow(line, left, y, StrataTheme.TEXT_SECONDARY);
            y += 10;
        }
        y += compact ? 8 : 14;
        font.drawString(TextFormatting.BOLD + I18n.format("cleanroom.strata.overview.stack_title"), left, y,
                StrataTheme.TEXT_MUTED);
        y += 12;

        int rowHeight = MathHelper.clamp(Math.max(72, bottom - 10 - y) / 3, 24, 48);
        this.overviewLeft = left;
        this.overviewTop = y;
        this.overviewWidth = width;
        this.overviewRowHeight = rowHeight;

        int stackBottom = y + rowHeight * this.bands.size();
        Gui.drawRect(left, y, left + width, stackBottom, StrataTheme.SURFACE_CARD);
        for (LayerBand band : this.bands.values()) {
            this.drawOverviewBand(band, y, mouseX, mouseY);
            y += rowHeight;
        }
        StrataTheme.drawBorder(left, this.overviewTop, left + width, stackBottom, StrataTheme.BORDER_SUBTLE);
    }

    /**
     * Shows or hides the band under the mouse. The last visible one stays.
     */
    boolean clickOverview(int mouseX, int mouseY) {
        for (Kind kind : Kind.values()) {
            if (!UiDraw.isMouseWithin(this.overviewLeft, this.overviewTop + kind.ordinal() * this.overviewRowHeight,
                    this.overviewWidth, this.overviewRowHeight, mouseX, mouseY)) {
                continue;
            }
            this.screen.playClick();
            if (!kind.isVisible() || this.bands.keySet().stream().filter(Kind::isVisible).count() > 1) {
                kind.filter.setValue(!kind.isVisible());
                this.refresh();
            }
            return true;
        }
        return false;
    }

    /**
     * Applies the edits and reloads what they touch.
     *
     * @return false when {@code order.json} couldn't be written, which leaves every edit unsaved
     */
    boolean apply() {
        LayerBand packs = this.bands.get(Kind.RESOURCE_PACKS);
        LayerBand strata = this.bands.get(Kind.STRATA_PACKS);
        LayerBand mods = this.bands.get(Kind.MODS);
        boolean reordered = strata.changed() || mods.changed();
        if (!reordered && !packs.changed()) {
            return true;
        }
        if (reordered) {
            Path dir = StratumProviders.strataPacksDir();
            try {
                LayerBand.writeOrder(dir, strata, mods);
            } catch (IOException | JsonParseException e) {
                CleanroomLog.strata()
                        .error("Couldn't write {} in {}, so the new order isn't saved", PackOrder.FILE, dir, e);
                return false;
            }
        }
        Minecraft mc = this.screen.mc;
        if (packs.changed()) {
            this.applyResourcePacks(packs);
        }
        this.bands.values().forEach(LayerBand::markSaved);
        IntegratedServer server = mc.getIntegratedServer();
        if (reordered && server != null) {
            server.reload();
        }
        mc.refreshResources();
        return true;
    }

    /**
     * Reads every pack from disk. Unsaved edits and the selection carry over to the packs that are still there.
     */
    void load() {
        Map<Kind, LayerBand> edited = new EnumMap<>(this.bands);
        this.releaseTextures();
        this.icons.clear();
        this.rowsByModId.clear();
        this.cancelDrag();
        for (Kind kind : Kind.values()) {
            this.bands.put(kind, new LayerBand(kind));
        }
        this.loadResourcePacks(this.bands.get(Kind.RESOURCE_PACKS));
        this.loadStrata(this.bands.get(Kind.STRATA_PACKS), this.bands.get(Kind.MODS));
        this.bands.forEach((kind, band) -> {
            band.markSaved();
            band.carryOver(edited.get(kind));
        });
        LayerRow old = this.selected;
        this.selected = old == null ? null : this.bands.get(old.band.kind).find(old);
    }

    private String needle() {
        return this.query.toLowerCase(Locale.ROOT);
    }

    private List<RowEntry> entries(List<LayerRow> rows, String needle) {
        return rows.stream().filter(row -> row.matches(needle)).map(RowEntry::new).toList();
    }

    private ScrollList.Entry divider(String key, String label, int color) {
        boolean collapsed = this.collapsedSections.contains(key);
        String display = (collapsed ? "▸ " : "▾ ") + label;
        return new ScrollList.Entry() {

            @Override
            public void drawEntry(int slot, int left, int top, int rowWidth, int rowHeight, int mouseX, int mouseY,
                    boolean hovered, float partialTicks) {
                FontRenderer font = StrataLayersView.this.screen.font();
                int labelWidth = font.getStringWidth(display);
                int center = left + rowWidth / 2;
                int y = top + rowHeight / 2;
                int lineColor = StrataTheme.withAlpha(color, hovered ? 170 : 110);
                Gui.drawRect(left + 4, y, Math.max(left + 4, center - labelWidth / 2 - 6), y + 1, lineColor);
                Gui.drawRect(Math.min(left + rowWidth - 4, center + labelWidth / 2 + 6), y, left + rowWidth - 4, y + 1,
                        lineColor);
                font.drawString(display, center - labelWidth / 2, y - 4, hovered ? StrataTheme.TEXT_PRIMARY : color);
            }

            @Override
            public boolean mousePressed(int slot, int mouseX, int mouseY, int button, int relativeX, int relativeY) {
                if (button != 0) {
                    return false;
                }
                if (!StrataLayersView.this.collapsedSections.add(key)) {
                    StrataLayersView.this.collapsedSections.remove(key);
                }
                StrataLayersView.this.screen.playClick();
                StrataLayersView.this.refresh();
                return true;
            }

        };
    }

    private void move(LayerRow row, int direction) {
        LayerRow neighbour = this.neighbour(row, direction);
        if (neighbour != null) {
            row.band.move(row, neighbour, direction > 0);
            this.screen.layersChanged();
        }
    }

    private void disable(LayerRow row) {
        row.band.disable(row);
        this.screen.layersChanged();
    }

    private void resetBand(Kind kind) {
        this.bands.get(kind).resetToDefaults();
        this.screen.layersChanged();
    }

    private void drawOverviewBand(LayerBand band, int top, int mouseX, int mouseY) {
        FontRenderer font = this.screen.font();
        Kind kind = band.kind;
        boolean visible = kind.isVisible();
        int left = this.overviewLeft;
        int width = this.overviewWidth;
        int right = left + width;
        int rowHeight = this.overviewRowHeight;
        if (UiDraw.isMouseWithin(left, top, width, rowHeight, mouseX, mouseY)) {
            Gui.drawRect(left + 3, top, right, top + rowHeight, 0x20FFFFFF);
        }
        Gui.drawRect(left + 1, top, left + 4, top + rowHeight, visible
                        ? kind.accent
                        : StrataTheme.withAlpha(kind.accent, 90));
        if (top > this.overviewTop) {
            Gui.drawRect(left + 4, top, right - 1, top + 1, StrataTheme.HAIRLINE);
        }

        int textLeft = left + 12;
        int titleTop = top + (rowHeight >= 36 ? 7 : (rowHeight >= 28 ? 5 : 4));
        String title = (visible ? TextFormatting.BOLD : "") + I18n.format(kind.titleKey);
        font.drawStringWithShadow(title, textLeft, titleTop,
                visible ? StrataTheme.TEXT_PRIMARY : StrataTheme.TEXT_MUTED);

        String count = kind == Kind.MODS
                ? I18n.format("cleanroom.packs.count", band.enabled.size())
                : band.enabled.size() + "/" + band.size() + " " + I18n.format("cleanroom.strata.active_lower");
        int countLeft = right - 10 - font.getStringWidth(count);
        if (countLeft > textLeft + font.getStringWidth(title) + 8) {
            font.drawString(count, countLeft, titleTop, visible ? kind.accent : StrataTheme.TEXT_DIM);
        }
        int textWidth = Math.max(0, width - 22);
        if (rowHeight >= 32) {
            font.drawString(font.trimStringToWidth(I18n.format(kind.priorityKey), textWidth), textLeft, titleTop + 12,
                    StrataTheme.TEXT_MUTED);
        }
        if (rowHeight >= 44) {
            font.drawString(font.trimStringToWidth(I18n.format(kind.taglineKey), textWidth), textLeft, titleTop + 23,
                    StrataTheme.TEXT_DIM);
        }
    }

    private void applyResourcePacks(LayerBand packs) {
        Minecraft mc = this.screen.mc;
        List<ResourcePackRepository.Entry> entries = new ArrayList<>();
        for (LayerRow row : packs.enabled.reversed()) {
            if (row.pack != null) {
                entries.add(row.pack);
            }
        }
        mc.getResourcePackRepository().setRepositories(entries);
        mc.gameSettings.resourcePacks.clear();
        mc.gameSettings.incompatibleResourcePacks.clear();
        for (ResourcePackRepository.Entry entry : entries) {
            mc.gameSettings.resourcePacks.add(entry.getResourcePackName());
            if (entry.getPackFormat() != LayerRow.COMPATIBLE_FORMAT) {
                mc.gameSettings.incompatibleResourcePacks.add(entry.getResourcePackName());
            }
        }
        mc.gameSettings.saveOptions();
    }

    private void loadResourcePacks(LayerBand band) {
        ResourcePackRepository repository = this.screen.mc.getResourcePackRepository();
        repository.updateRepositoryEntriesAll();
        Obj2ObjOrderedMap<String, ResourcePackRepository.Entry> entries = Obj2ObjMap.linked();
        repository.getRepositoryEntriesAll().forEach(entry -> entries.put(entry.getResourcePackName(), entry));

        IResourcePack server = repository.getServerResourcePack();
        if (server != null) {
            band.enabled.add(this.fixedRow(band, "Server", server));
        }
        for (ResourcePackRepository.Entry entry : repository.getRepositoryEntries().reversed()) {
            // The current entry replaces an enabled one whose file has changed
            ResourcePackRepository.Entry current = entries.remove(entry.getResourcePackName());
            if (current != null) {
                band.enabled.add(resourcePackRow(band, current));
            }
        }
        band.enabled.add(this.fixedRow(band, "Default", repository.rprDefaultResourcePack));
        entries.forEach((_, entry) -> band.available.add(resourcePackRow(band, entry)));
    }

    private void loadStrata(LayerBand packBand, LayerBand modBand) {
        Path dir = StratumProviders.strataPacksDir();
        List<Stratum> strata = new ArrayList<>(StratumProviders.mods().get());
        List<String> found;
        try {
            strata.addAll(StratumProviders.packs(Stratum.Band.STRATA_PACKS, dir));
            Map<String, String> aliases = StratumProviders.dropAliases(strata);
            found = strata.stream().map(Stratum::name).toList();
            PackOrder order = PackOrder.read(dir).resolve(strata, aliases);

            List<Stratum> enabled = new ArrayList<>();
            List<Stratum> disabled = new ArrayList<>();
            for (Stratum stratum : strata) {
                boolean off = stratum.isPack() && order.disabled().contains(stratum.name());
                (off ? disabled : enabled).add(stratum);
            }
            enabled = order.place(enabled);
            disabled.sort(Stratum.LAYER_ORDER);
            for (Stratum stratum : enabled.reversed()) {
                if (stratum.isMod()) {
                    modBand.enabled.add(this.modRow(modBand, stratum));
                } else {
                    packBand.enabled.add(this.packRow(packBand, stratum, aliases));
                }
            }
            for (Stratum stratum : disabled.reversed()) {
                packBand.available.add(this.packRow(packBand, stratum, aliases));
            }
        } finally {
            new Strata(strata).close();
        }

        Comparator<LayerRow> unlisted = Comparator.<LayerRow>comparingInt(row -> found.indexOf(row.stratum.name()))
                .reversed();
        modBand.setDefaults(modBand.enabled.stream().sorted(unlisted).toList());
        List<LayerRow> packs = new ArrayList<>(packBand.enabled);
        packs.addAll(packBand.available);
        packs.sort(unlisted);
        packBand.setDefaults(packs);
    }

    private LayerRow fixedRow(LayerBand band, String title, IResourcePack pack) {
        LayerRow row = new LayerRow(band, title, title, Set.of());
        row.fixed = true;
        row.subtitle = pack.getPackName();
        try {
            PackMetadataSection metadata = pack.getPackMetadata(
                    this.screen.mc.getResourcePackRepository().rprMetadataSerializer, "pack");
            if (metadata != null) {
                row.summary = metadata.getPackDescription().getFormattedText();
            }
        } catch (IOException | RuntimeException e) {
            CleanroomLog.strata().warn("Couldn't read the metadata of pack {}: {}", pack.getPackName(), e.toString());
        }
        row.description = row.summary;
        this.setIcon(row, pack.getPackName(), pack::getPackImage);
        return row;
    }

    private LayerRow modRow(LayerBand band, Stratum mod) {
        ModEntry entry = ModCatalog.find(mod);
        LayerRow row = new LayerRow(band, mod.name(), entry == null ? mod.name() : entry.type().style + entry.name(),
                mod.modIds());
        row.stratum = mod;
        row.mod = entry;
        row.summary = entry == null || entry.version().isBlank() ? mod.name() : entry.version();
        row.subtitle = I18n.format("cleanroom.gui.mod_id", mod.name());
        if (entry != null) {
            ModCatalog.loadItemIcon(entry);
        }
        mod.modIds().forEach(id -> this.rowsByModId.put(id.toLowerCase(Locale.ROOT), row));
        return row;
    }

    private LayerRow packRow(LayerBand band, Stratum pack, Map<String, String> aliases) {
        StratumMetadata metadata = StratumMetadata.read(pack.source());
        Set<String> ids = new HashSet<>();
        ids.add(pack.name());
        aliases.forEach((alias, name) -> {
            if (name.equals(pack.name())) {
                ids.add(alias);
            }
        });
        String file = pack.name().substring(pack.name().indexOf('/') + 1);
        LayerRow row = new LayerRow(band, pack.name(), metadata.name() == null ? file : metadata.name(), ids);
        row.stratum = pack;
        row.metadata = metadata;
        row.subtitle = StratumProviders.PACKS_DIR + "/" + file;
        row.badge = I18n.format(pack.legacy() ? "cleanroom.strata.layout.legacy" : "cleanroom.strata.layout.strata");
        row.summary = metadata.summary();
        row.description = metadata.description();
        byte[] icon = metadata.icon();
        if (icon != null) {
            this.setIcon(row, pack.name(), () -> TextureUtil.readBufferedImage(new ByteArrayInputStream(icon)));
        }
        return row;
    }

    private void setIcon(LayerRow row, String pack, IOSupplier<@Nullable BufferedImage> source) {
        PackIcon icon = new PackIcon(pack, source);
        this.icons.add(icon);
        row.icon = icon::bind;
    }

    private final class RowEntry implements ScrollList.Entry {

        private final LayerRow row;

        RowEntry(LayerRow row) {
            this.row = row;
        }

        private static boolean isOverControl(int left, int rowTop, int mouseX, int mouseY) {
            return UiDraw.isMouseWithin(left, rowTop + CONTROL_CENTER - CONTROL_SIZE / 2, CONTROL_SIZE, CONTROL_SIZE,
                    mouseX, mouseY);
        }

        @Override
        public void drawEntry(int slot, int left, int top, int rowWidth, int rowHeight, int mouseX, int mouseY,
                boolean hovered, float partialTicks) {
            StrataLayersView view = StrataLayersView.this;
            StrataScreen screen = view.screen;
            FontRenderer font = screen.font();
            LayerRow row = this.row;
            boolean selected = view.selected == row;
            boolean enabled = row.enabled();
            boolean dragging = view.dragged == row;
            int right = left + rowWidth;
            int bottom = top + rowHeight;
            int accent = row.band.kind.accent;

            if (!row.compatible()) {
                StrataTheme.drawPanel(left, top, right, bottom, selected ? 0x55772222 : StrataTheme.DANGER_TINT,
                        selected ? StrataTheme.DANGER : 0xAA883333);
            } else if (selected) {
                StrataTheme.drawPanel(left, top, right, bottom, StrataTheme.withAlpha(accent, 38),
                        StrataTheme.withAlpha(accent, 150));
                StrataTheme.drawAccentBar(left + 1, top + 1, bottom - 1, 3, accent);
            } else if (hovered) {
                StrataTheme.drawPanel(left, top, right, bottom, StrataTheme.SURFACE_CARD_HOVER,
                        StrataTheme.BORDER_SUBTLE);
            } else if (!enabled) {
                StrataTheme.drawAccentBar(left + 1, top + 3, bottom - 3, 2, StrataTheme.withAlpha(accent, 110));
            }
            if (dragging) {
                Gui.drawRect(left, top, right, bottom, 0x44000000);
            }

            int iconSize = 20;
            int iconLeft = left + 6;
            int iconTop = top + (rowHeight - iconSize) / 2;
            if (row.mod != null) {
                screen.drawModIcon(row.mod, iconLeft, iconTop, iconSize);
            } else {
                float tint = enabled ? 1.0F : 0.55F;
                screen.drawPackIcon(row, iconLeft, iconTop, iconSize, tint);
            }

            int reserved = this.drawControls(right, top, mouseX, mouseY, enabled, !dragging && (hovered || selected));
            int textLeft = iconLeft + iconSize + 5;
            font.drawStringWithShadow(screen.trim(row.title, Math.max(18, right - textLeft - reserved)), textLeft,
                    top + 4, enabled ? (selected ? 0xFFFFFFFF : StrataTheme.TEXT_PRIMARY) : StrataTheme.TEXT_MUTED);

            int pillTop = top + 15;
            String kind = row.band.kind.pillLabel();
            int pillWidth = enabled
                    ? StrataTheme.drawAccentPill(font, kind, textLeft, pillTop, accent)
                    : StrataTheme.drawPill(font, kind, textLeft, pillTop, 0x44000000, StrataTheme.HAIRLINE,
                            StrataTheme.TEXT_DIM);
            int summaryLeft = textLeft + pillWidth + 4;
            int summaryWidth = right - 6 - summaryLeft;
            if (summaryWidth > 12) {
                font.drawString(screen.trim(row.summary, summaryWidth), summaryLeft, pillTop + 2, StrataTheme.TEXT_DIM);
            }

            if (view.dropTarget == row) {
                int lineTop = view.dropAfter ? bottom : top - 1;
                Gui.drawRect(left, lineTop, right, lineTop + 2, accent);
            }
        }

        @Override
        public boolean mousePressed(int slot, int mouseX, int mouseY, int button, int relativeX, int relativeY) {
            if (button != 0) {
                return false;
            }
            StrataLayersView view = StrataLayersView.this;
            view.select(this.row);
            if (this.row.fixed) {
                return true;
            }
            int right = view.list.getListRight();
            int top = view.list.getRowTop(slot);
            if (!this.row.enabled()) {
                if (isOverEnable(right, top, mouseX, mouseY)) {
                    view.screen.playClick();
                    view.screen.requestEnable(this.row);
                }
            } else if (this.canDisable() && isOverControl(this.disableLeft(right), top, mouseX, mouseY)) {
                view.screen.playClick();
                view.disable(this.row);
            } else if (this.canMove(1) && isOverControl(this.downLeft(right), top, mouseX, mouseY)) {
                view.screen.playClick();
                view.move(this.row, 1);
            } else if (this.canMove(-1) && isOverControl(this.upLeft(right), top, mouseX, mouseY)) {
                view.screen.playClick();
                view.move(this.row, -1);
            } else {
                view.dragged = this.row;
            }
            return true;
        }

        /**
         * @return how much of the title's line the controls take
         */
        private int drawControls(int right, int top, int mouseX, int mouseY, boolean enabled, boolean active) {
            if (this.row.fixed) {
                Glyph.LOCK.draw(right - 10, top + CONTROL_CENTER, StrataTheme.TEXT_DIM);
                return 18;
            }
            if (!enabled) {
                if (!active) {
                    return 6;
                }
                int buttonLeft = enableLeft(right);
                int buttonTop = enableTop(top);
                boolean over = isOverEnable(right, top, mouseX, mouseY);
                StrataTheme.drawPanel(buttonLeft, buttonTop, buttonLeft + ENABLE_SIZE, buttonTop + ENABLE_SIZE,
                        over ? StrataTheme.withAlpha(StrataTheme.APPLY_GREEN, 75) : StrataTheme.SURFACE_INSET,
                        over ? StrataTheme.APPLY_GREEN : StrataTheme.BORDER_SUBTLE);
                Glyph.PLUS.draw(buttonLeft + ENABLE_SIZE / 2, buttonTop + ENABLE_SIZE / 2,
                        over ? 0xFFFFFFFF : StrataTheme.APPLY_GREEN);
                return 22;
            }
            if (!active) {
                FontRenderer font = StrataLayersView.this.screen.font();
                String rank = "#" + this.row.rank();
                int rankWidth = font.getStringWidth(rank);
                font.drawString(rank, right - rankWidth - 6, top + 4, StrataTheme.TEXT_DIM);
                return rankWidth + 10;
            }
            int arrowTint = StrataTheme.withAlpha(this.row.band.kind.accent, 55);
            if (this.canDisable()) {
                this.drawControl(Glyph.CLOSE, this.disableLeft(right), top, mouseX, mouseY, true,
                        StrataTheme.DANGER_TINT, StrataTheme.DANGER, StrataTheme.TEXT_MUTED);
            }
            this.drawControl(Glyph.DOWN, this.downLeft(right), top, mouseX, mouseY, this.canMove(1), arrowTint,
                    0xFFFFFFFF, StrataTheme.TEXT_SECONDARY);
            this.drawControl(Glyph.UP, this.upLeft(right), top, mouseX, mouseY, this.canMove(-1), arrowTint, 0xFFFFFFFF,
                    StrataTheme.TEXT_SECONDARY);
            return right - this.upLeft(right) + 3;
        }

        private void drawControl(Glyph glyph, int left, int rowTop, int mouseX, int mouseY, boolean usable,
                int hoverFill, int hoverColor, int color) {
            int centerY = rowTop + CONTROL_CENTER;
            boolean over = usable && isOverControl(left, rowTop, mouseX, mouseY);
            if (over) {
                Gui.drawRect(left, centerY - CONTROL_SIZE / 2, left + CONTROL_SIZE, centerY + CONTROL_SIZE / 2 + 1,
                        hoverFill);
            }
            glyph.draw(left + CONTROL_SIZE / 2, centerY, usable ? (over ? hoverColor : color) : StrataTheme.TEXT_DIM);
        }

        private boolean canDisable() {
            return this.row.band.kind != Kind.MODS;
        }

        private boolean canMove(int direction) {
            return StrataLayersView.this.neighbour(this.row, direction) != null;
        }

        private int disableLeft(int right) {
            return right - 15;
        }

        private int downLeft(int right) {
            return right - (this.canDisable() ? 28 : 15);
        }

        private int upLeft(int right) {
            return this.downLeft(right) - 12;
        }

    }

}
