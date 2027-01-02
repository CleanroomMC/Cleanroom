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
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.client.strata.LayerBand.Kind;
import com.cleanroommc.cleanroom.client.strata.StrataButton.Glyph;
import com.cleanroommc.cleanroom.client.strata.StrataButton.Style;
import com.cleanroommc.cleanroom.client.ui.ScrollList;
import com.cleanroommc.cleanroom.client.ui.UiDraw;
import com.cleanroommc.cleanroom.strata.source.Stratum;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The right pane of {@link StrataScreen}. It shows the selected mod or pack and what can be done with it.
 */
final class StrataDetailsPane {

    private static final int STAR_SIZE = 18;
    private static final int UPDATE_SIZE = 8;
    private static final int META_ROW_HEIGHT = 12;
    // The first pill row's offset from the mod's name, then the distance between rows
    private static final int PILL_OFFSET = 22;
    private static final int PILL_ROW = StrataTheme.PILL_HEIGHT + 6;
    private static final int LINE_HEIGHT = 10;
    private static final int TEXT_OFFSET = 3;
    // The description's lines that keep the details in their own panel
    private static final int MIN_LINES = 3;

    private final StrataScreen screen;
    private final Map<StrataButton, String> tooltips = new HashMap<>();
    private final List<ScrollList.Entry> meta = new ArrayList<>();

    private @Nullable ModEntry mod;
    private @Nullable LayerRow layer;
    private List<FacetType<?>> facetPills = List.of();
    private boolean compact;
    private int paneLeft;
    private int top;
    private int right;
    private int bottom;
    private int left;
    private int width;
    private int bannerHeight;
    private int nameTop;
    private int iconSize;
    private int iconTop;
    private int descriptionTop;
    private int descriptionBottom;
    private int metaTop;
    // Where the update icon was last drawn, or -1
    private int updateLeft = -1;
    private int updateTop;
    private ScrollList<ScrollList.Entry> description;
    private StrataButton upButton;
    private StrataButton downButton;
    private StrataButton toggleButton;
    private StrataButton configButton;
    private StrataButton websiteButton;
    private StrataButton issuesButton;
    private StrataButton layerButton;
    private List<StrataButton> buttons = List.of();

    StrataDetailsPane(StrataScreen screen) {
        this.screen = screen;
    }

    static List<FacetType<?>> facetPills(ModEntry mod, @Nullable LayerRow layer) {
        Set<String> scanned = Set.of();
        SourceIndex index = SourceIndex.current();
        if (index != null && layer != null && layer.stratum != null && layer.stratum.isMod()) {
            SourceScan scan = index.source(layer.stratum.source().path());
            if (scan != null) {
                scanned = scan.facetIds();
            }
        }
        // Some libraries have no source of their own to scan
        boolean library = mod.type() == ModEntry.Type.LIBRARY;
        List<FacetType<?>> pills = new ArrayList<>();
        for (FacetType<?> facet : Facets.ALL) {
            if (!facet.hidden() && (scanned.contains(facet.id()) || library && facet == Facets.LIBRARIES)) {
                pills.add(facet);
            }
        }
        return pills;
    }

    private static boolean isPresent(@Nullable String text) {
        return text != null && !text.isBlank();
    }

    void init(int paneLeft, int top, int right, int bottom, boolean compact) {
        int padding = compact ? 8 : 14;
        this.compact = compact;
        this.paneLeft = paneLeft;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
        this.left = paneLeft + padding;
        this.width = Math.max(80, right - this.left - padding);
        this.bannerHeight = compact ? 26 : 38;
        this.nameTop = this.bannerTop() + this.bannerHeight + (compact ? 4 : 6);
        this.iconSize = compact ? 36 : 48;
        this.iconTop = top + (compact ? 8 : 12);

        this.description = new ScrollList<>(this.screen.mc, this.left, top, this.width, 0, LINE_HEIGHT);
        this.description.setPadding(7, 7, 2);
        this.description.setScrollBar(6, 9);

        StrataLayersView layers = this.screen.layers();
        this.upButton = this.button(() -> layers.moveSelected(-1)).glyphIcon(Glyph.UP);
        this.downButton = this.button(() -> layers.moveSelected(1)).glyphIcon(Glyph.DOWN);
        this.toggleButton = this.button(layers::toggleSelected);
        this.configButton = this.button(() -> this.mod.openConfig(this.screen.mc, this.screen)).spriteIcon(10, 0);
        this.websiteButton = this.button(() -> this.screen.openLink(this.mod.homepage())).spriteIcon(20, 0);
        this.issuesButton = this.button(() -> this.screen.openLink(this.mod.issueTracker())).spriteIcon(30, 0);
        this.layerButton = this.button(() -> this.screen.showLayer(this.layer)).glyphIcon(Glyph.UP);
        this.buttons = List.of(this.upButton, this.downButton, this.toggleButton, this.configButton, this.websiteButton,
                this.issuesButton, this.layerButton);
    }

    ScrollList<?> description() {
        return this.description;
    }

    /**
     * @param mod   shown instead of its layer when there is one
     * @param layer the layer of {@code mod}, or the pack to show
     */
    void show(@Nullable ModEntry mod, @Nullable LayerRow layer) {
        this.mod = mod;
        this.layer = layer;
        this.facetPills = List.of();
        this.meta.clear();
        this.tooltips.clear();
        this.buttons.forEach(button -> button.visible = false);
        this.description.setVisible(false);
        if (mod != null) {
            ModCatalog.loadBanner(mod);
            ModCatalog.loadBackground(mod);
            this.layOutMod(mod, layer);
        } else if (layer != null) {
            this.layOutPack(layer);
        }
    }

    void draw(int mouseX, int mouseY, float partialTicks) {
        this.updateLeft = -1;
        int accent = this.layer != null && this.screen.showsLayers()
                ? this.layer.band.kind.accent
                : this.screen.accent();
        StrataTheme.drawVerticalGradient(this.paneLeft, this.top, this.right, this.top + 88, StrataTheme.withAlpha(
                        accent, 22),
                StrataTheme.withAlpha(accent, 0));
        if (this.mod != null) {
            this.drawMod(this.mod, mouseX, mouseY);
            this.drawText(mouseX, mouseY, partialTicks);
        } else if (this.layer != null) {
            this.drawPack(this.layer, mouseX, mouseY);
            this.drawText(mouseX, mouseY, partialTicks);
        } else if (this.screen.showsLayers()) {
            this.screen
                    .layers()
                    .drawOverview(this.left, this.top, this.width, this.bottom, this.compact, mouseX, mouseY);
        } else {
            FontRenderer font = this.screen.font();
            this.screen.drawCenteredString(font, I18n.format("cleanroom.gui.no_mods"), this.left + this.width / 2,
                    (this.top + this.bottom - font.FONT_HEIGHT) / 2, StrataTheme.TEXT_MUTED);
        }
    }

    /**
     * Shows the tooltip of the button under the mouse, if there is one.
     */
    void drawTooltips() {
        this.tooltips.forEach((button, tooltip) -> {
            if (button.visible && button.isMouseOver()) {
                this.screen.setTooltip(tooltip);
            }
        });
    }

    boolean click(int mouseX, int mouseY) {
        if (this.mod == null) {
            return this.layer == null
                    && this.screen.showsLayers()
                    && this.screen.layers().clickOverview(mouseX, mouseY);
        }
        if (this.hasStar() && this.isOverStar(mouseX, mouseY)) {
            ModCatalog.toggleFavourite(this.mod.id());
            this.screen.playClick();
            this.screen.refreshList();
            return true;
        }
        ModEntry.Update update = this.mod.update();
        if (update != null && update.updatable() && isPresent(update.url()) && this.isOverUpdate(mouseX, mouseY)) {
            this.screen.openLink(update.url());
            return true;
        }
        return false;
    }

    private StrataButton button(Runnable onPress) {
        return this.screen.add(new StrataButton(0, 0, 20, 20, "", _ -> onPress.run()));
    }

    private int bannerTop() {
        return this.top + (this.compact ? 4 : 8);
    }

    private void layOutMod(ModEntry mod, @Nullable LayerRow layer) {
        this.facetPills = this.screen.showsLayers() ? List.of() : facetPills(mod, layer);
        int gap = 4;
        int extraPills = this.facetPills.isEmpty() ? 0 : PILL_ROW;
        int buttonTop = this.nameTop + PILL_OFFSET + StrataTheme.PILL_HEIGHT + extraPills + 8;
        boolean movable = layer != null && this.screen.showsLayers();
        boolean linked = layer != null && !movable;
        int arrowsWidth = movable ? (24 + gap) * 2 : 0;
        int count = linked ? 4 : 3;
        int buttonWidth = Math.min(movable ? 78 : 86, (this.width - arrowsWidth - gap * (count - 1)) / count);
        int x = this.left + Math.max(0, (this.width - arrowsWidth - (buttonWidth + gap) * count + gap) / 2);
        if (movable) {
            this.placeArrows(layer, x, buttonTop, gap);
            x += arrowsWidth;
        }
        this.placeLabelled(this.configButton, x, buttonTop, buttonWidth, mod.hasConfig(), StrataTheme.ACCENT_MODS,
                "cleanroom.gui.config");
        x += buttonWidth + gap;
        this.placeLabelled(this.websiteButton, x, buttonTop, buttonWidth, isPresent(mod.homepage()),
                StrataTheme.ACCENT_MODS, "cleanroom.gui.website");
        x += buttonWidth + gap;
        this.placeLabelled(this.issuesButton, x, buttonTop, buttonWidth, isPresent(mod.issueTracker()),
                StrataTheme.ACCENT_MODS, "cleanroom.gui.submit_bug");
        if (linked) {
            x += buttonWidth + gap;
            this.placeLabelled(this.layerButton, x, buttonTop, buttonWidth, true, StrataTheme.ACCENT_STRATA,
                    "cleanroom.strata.action.view_in_strata");
        }

        this.addMeta("authors", mod.authors());
        this.addMeta("licenses", mod.license());
        this.addMeta("credits", mod.credits());
        this.addMeta(mod.type() == ModEntry.Type.LIBRARY ? "required_by" : "parent_mod", mod.parentName());
        this.addMeta("child_mods", mod.childNames());
        if (layer != null && layer.stratum != null && layer.stratum.isMod()) {
            Stratum stratum = layer.stratum;
            this.addMeta("source", String.valueOf(stratum.source().path().getFileName()));
            if (stratum.modIds().size() > 1) {
                this.addMeta("mod_ids", String.join(", ", stratum.modIds()));
            }
        }
        this.layOutText(buttonTop + 28, mod.description());
    }

    private void layOutPack(LayerRow layer) {
        int gap = 6;
        int buttonTop = Math.max(this.iconTop + this.iconSize, this.iconTop + 34 + StrataTheme.PILL_HEIGHT)
                + (this.compact ? 6 : 8);
        int x = this.left + (this.width - 24 * 3 - gap * 2) / 2;
        this.placeArrows(layer, x, buttonTop, gap);
        boolean enabled = layer.enabled();
        this.toggleButton.style(enabled ? Style.DANGER : Style.PRIMARY).glyphIcon(enabled ? Glyph.CLOSE : Glyph.PLUS);
        this.placeIcon(this.toggleButton, x + (24 + gap) * 2, buttonTop, !layer.fixed,
                enabled ? StrataTheme.DANGER : StrataTheme.APPLY_GREEN,
                enabled ? "cleanroom.strata.action.deactivate" : "cleanroom.strata.action.activate");

        this.addMeta("source", layer.subtitle);
        this.addMeta("type", layer.badge);
        this.addMeta("status", layer.fixed
                        ? I18n.format("cleanroom.packs.fixed")
                        : enabled
                                ? I18n.format("cleanroom.packs.position", layer.rank(), layer.band.enabled.size())
                                : I18n.format("cleanroom.strata.status.inactive"));
        if (layer.metadata != null) {
            this.addMeta("dependencies", StrataLayersView.describe(layer.metadata.dependencies()));
            this.addMeta("conflicts", StrataLayersView.describe(layer.metadata.conflicts()));
        }
        this.layOutText(buttonTop + 28, layer.description);
    }

    private void placeArrows(LayerRow layer, int x, int y, int gap) {
        StrataLayersView layers = this.screen.layers();
        int accent = layer.band.kind.accent;
        this.placeIcon(this.upButton, x, y, layers.neighbour(layer, -1) != null, accent, "cleanroom.packs.move_up");
        this.placeIcon(this.downButton, x + 24 + gap, y, layers.neighbour(layer, 1) != null, accent,
                "cleanroom.packs.move_down");
    }

    private void placeIcon(StrataButton button, int x, int y, boolean enabled, int accent, String tooltipKey) {
        this.place(button, x, y, 24, enabled, accent);
        button.displayString = "";
        this.tooltips.put(button, I18n.format(tooltipKey));
    }

    private void placeLabelled(StrataButton button, int x, int y, int width, boolean enabled, int accent, String key) {
        this.place(button, x, y, width, enabled, accent);
        String label = I18n.format(key);
        if (width < 44) {
            button.displayString = "";
            this.tooltips.put(button, label);
        } else {
            button.displayString = label;
        }
    }

    private void place(StrataButton button, int x, int y, int width, boolean enabled, int accent) {
        button.visible = true;
        button.x = x;
        button.y = y;
        button.width = Math.max(16, width);
        button.enabled = enabled;
        button.accent(accent);
    }

    private void addMeta(String key, @Nullable String value) {
        if (!isPresent(value)) {
            return;
        }
        String label = I18n.format("cleanroom.strata.meta." + key) + ": ";
        String text = value.trim();
        this.meta.add((_, x, y, rowWidth, _, mouseX, mouseY, hovered, _) -> {
            FontRenderer font = this.screen.font();
            int labelWidth = font.getStringWidth(label);
            font.drawString(label, x, y + TEXT_OFFSET, StrataTheme.TEXT_DIM);
            this.screen.drawTrimmed(text, x + labelWidth, y + TEXT_OFFSET, Math.max(20, rowWidth - labelWidth),
                    StrataTheme.TEXT_SECONDARY, hovered ? mouseX : -1, mouseY);
        });
    }

    private int metaColumns() {
        return this.width >= 280 && this.meta.size() > 1 ? 2 : 1;
    }

    private void layOutText(int top, String text) {
        int limit = this.bottom - 8;
        FontRenderer font = this.screen.font();
        String trimmed = text.trim();
        boolean described = !trimmed.isEmpty();
        int color = described ? StrataTheme.TEXT_SECONDARY : StrataTheme.TEXT_DIM;
        List<ScrollList.Entry> lines = new ArrayList<>();
        // The narrower width, so a scroll bar never covers text
        for (String line : font.listFormattedStringToWidth(described
                        ? trimmed
                        : I18n.format("cleanroom.strata.no_description"),
                Math.max(1, this.width - 18))) {
            String clean = line.replace("\r", "").trim();
            lines.add((_, x, y, _, _, _, _, _, _) -> font.drawStringWithShadow(clean, x, y + TEXT_OFFSET, color));
        }

        int rows = Math.ceilDiv(this.meta.size(), this.metaColumns());
        this.metaTop = limit - rows * META_ROW_HEIGHT - 10;
        boolean pinned = rows > 0 && this.metaTop - 6 - top >= Math.min(lines.size(), MIN_LINES) * LINE_HEIGHT + 8;
        if (rows > 0 && !pinned) {
            // A short pane has no room for two panels, so the details scroll with the description
            lines.add((_, _, _, _, _, _, _, _, _) -> { });
            lines.addAll(this.meta);
            this.meta.clear();
        }
        this.descriptionTop = top;
        this.descriptionBottom = pinned ? this.metaTop - 6 : limit;

        // Inside the panel's border, ending between two lines so none is cut before scrolling
        int height = Math.floorDiv(this.descriptionBottom - top - 8, LINE_HEIGHT) * LINE_HEIGHT + 6;
        this.description.setBounds(this.left + 1, top + 1, this.width - 2, Math.max(0, height));
        this.description.setVisible(true);
        this.description.replaceEntries(lines);
        this.description.setAmountScrolled(0);
    }

    private void drawMod(ModEntry mod, int mouseX, int mouseY) {
        int heroHeight = this.compact ? 66 : 86;
        ImageInfo background = ModCatalog.currentBackground();
        UiDraw.drawCoverFade(this.screen.mc, background.resource(), background.width(), background.height(),
                this.paneLeft, this.top, this.right - this.paneLeft, Math.max(heroHeight + 48,
                        (this.bottom - this.top) / 2),
                0.0F, 0.55F, 0.30F, 0.12F, 0.0F);
        StrataTheme.drawVerticalGradient(this.paneLeft, this.top, this.right, this.top + heroHeight + 24, 0x550B0F16,
                0xCC0B0F16);
        this.drawBanner(mod);

        boolean star = this.hasStar();
        this.screen.drawHeading(mod.name(), this.left, this.nameTop, star
                        ? Math.max(40, this.width - STAR_SIZE - 8)
                        : this.width);
        if (star) {
            this.drawStar(mod, mouseX, mouseY);
        }

        int pillTop = this.nameTop + PILL_OFFSET;
        int x = this.left;
        if (this.screen.showsLayers()) {
            x = this.drawAccentPill(Kind.MODS.pillLabel(), x, pillTop, StrataTheme.ACCENT_MODS);
        } else if (!this.facetPills.isEmpty()) {
            int fx = this.left;
            for (FacetType<?> pill : this.facetPills) {
                int next = this.drawAccentPill(pill.displayName(), fx, pillTop, pill.displayColor());
                if (next == fx) {
                    break;
                }
                fx = next;
            }
            pillTop += PILL_ROW;
        }
        String version = mod.version().isBlank() ? mod.innerVersion() : mod.version();
        if (!version.isBlank()) {
            int versionLeft = x;
            x = this.drawPill("v" + version, x, pillTop, StrataTheme.TEXT_SECONDARY);
            if (!mod.innerVersion().isBlank()
                    && !mod.innerVersion().equals(version)
                    && UiDraw.isMouseWithin(versionLeft, pillTop, x - versionLeft, StrataTheme.PILL_HEIGHT, mouseX,
                            mouseY)) {
                this.screen.setTooltip(I18n.format("cleanroom.gui.inner_version", mod.innerVersion()));
            }
        }
        ModEntry.Update update = mod.update();
        if (update != null) {
            this.updateLeft = x;
            this.updateTop = pillTop + 1;
            StrataTheme.drawUpdateIcon(this.screen.mc, update.status(), x, this.updateTop);
            String text = update.text();
            if (text != null && this.isOverUpdate(mouseX, mouseY)) {
                this.screen.setTooltip(text);
            }
            x += UPDATE_SIZE + 5;
        }
        x = this.drawPill(mod.id(), x, pillTop, StrataTheme.TEXT_MUTED);
        if (this.layer != null && this.screen.showsLayers()) {
            this.drawAccentPill(I18n.format("cleanroom.strata.layer_rank", this.layer.rank(),
                            this.layer.band.enabled.size()),
                    x, pillTop, StrataTheme.ACCENT_MODS);
        }
    }

    private void drawBanner(ModEntry mod) {
        ImageInfo banner = ModCatalog.getBanner(mod.id());
        int bannerWidth = banner.width();
        int height = banner.height();
        if (bannerWidth > this.width) {
            height = this.width * height / bannerWidth;
            bannerWidth = this.width;
        }
        if (height > this.bannerHeight) {
            height = this.bannerHeight;
            bannerWidth = height * banner.width() / banner.height();
        }
        int y = this.bannerTop() + (this.bannerHeight - height) / 2;
        if (banner.resource() == ModCatalog.MINECRAFT_LOGO) {
            // Its sheet has more room below the logo than above
            y += 3;
        }
        this.screen.mc.getTextureManager().bindTexture(banner.resource());
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        UiDraw.enableAlphaBlend();
        Gui.drawScaledCustomSizeModalRect(this.left, y, 0.0F, 0.0F, banner.width(), banner.height(), bannerWidth,
                height, banner.width(), banner.height());
        UiDraw.disableAlphaBlend();
    }

    private void drawStar(ModEntry mod, int mouseX, int mouseY) {
        boolean favourite = ModCatalog.isFavourite(mod.id());
        boolean over = this.isOverStar(mouseX, mouseY);
        int x = this.starLeft();
        int y = this.nameTop - 1;
        StrataTheme.drawPanel(x, y, x + STAR_SIZE, y + STAR_SIZE, favourite
                        ? StrataTheme.withAlpha(StrataTheme.ACCENT_RESOURCES, 48)
                        : (over ? StrataTheme.SURFACE_CARD_HOVER : StrataTheme.SURFACE_CARD),
                favourite
                        ? StrataTheme.ACCENT_RESOURCES
                        : (over ? StrataTheme.BORDER_ACTIVE : StrataTheme.BORDER_SUBTLE));
        (favourite ? Glyph.STAR : Glyph.STAR_OUTLINE).draw(x + STAR_SIZE / 2, y + STAR_SIZE / 2,
                favourite ? StrataTheme.ACCENT_RESOURCES : StrataTheme.TEXT_MUTED);
        if (over) {
            this.screen.setTooltip(I18n.format(favourite
                            ? "cleanroom.gui.remove_favourite"
                            : "cleanroom.gui.favourite"));
        }
    }

    private void drawPack(LayerRow layer, int mouseX, int mouseY) {
        int accent = layer.band.kind.accent;
        StrataTheme.drawHorizontalGradient(this.paneLeft, this.top, this.right, this.iconTop + this.iconSize + 10,
                StrataTheme.withAlpha(accent, 28), StrataTheme.withAlpha(accent, 0));
        StrataTheme.drawPanel(this.left - 1, this.iconTop - 1, this.left + this.iconSize + 1,
                this.iconTop + this.iconSize + 1, StrataTheme.SURFACE_INSET, StrataTheme.withAlpha(accent, 130));
        this.screen.drawPackIcon(layer, this.left, this.iconTop, this.iconSize, 1.0F);

        int textLeft = this.left + this.iconSize + 10;
        int textWidth = Math.max(40, this.width - this.iconSize - 10);
        this.screen.drawHeading(layer.title, textLeft, this.iconTop + 1, textWidth);
        this.screen.drawTrimmed(layer.subtitle, textLeft, this.iconTop + 21, textWidth, StrataTheme.TEXT_MUTED, mouseX,
                mouseY);

        int pillTop = this.iconTop + 34;
        String kind = layer.band.kind.pillLabel();
        int x = this.drawAccentPill(kind, textLeft, pillTop, accent);
        if (layer.metadata != null && isPresent(layer.metadata.version())) {
            x = this.drawPill("v" + layer.metadata.version(), x, pillTop, StrataTheme.TEXT_SECONDARY);
        }
        if (!layer.compatible()) {
            x = this.drawAccentPill(I18n.format(layer.format < LayerRow.COMPATIBLE_FORMAT
                                    ? "resourcePack.incompatible.old"
                                    : "resourcePack.incompatible.new"),
                    x, pillTop, StrataTheme.DANGER);
        } else if (layer.fixed) {
            x = this.drawPill(I18n.format("cleanroom.packs.fixed"), x, pillTop, StrataTheme.TEXT_SECONDARY);
        } else if (layer.enabled()) {
            x = this.drawAccentPill(I18n.format("cleanroom.strata.status.active_rank", layer.rank(),
                            layer.band.enabled.size()),
                    x, pillTop, accent);
        } else {
            x = this.drawPill(I18n.format("cleanroom.strata.status.inactive"), x, pillTop, StrataTheme.TEXT_MUTED);
        }
        if (!layer.badge.isEmpty() && !layer.badge.equals(kind)) {
            this.drawPill(layer.badge, x, pillTop, StrataTheme.TEXT_SECONDARY);
        }
    }

    private int drawPill(String text, int x, int y, int color) {
        return this.drawPill(text, x, y, StrataTheme.SURFACE_INSET, StrataTheme.BORDER_SUBTLE, color);
    }

    /**
     * @return where the next pill goes, which is {@code x} when this one didn't fit
     */
    private int drawPill(String text, int x, int y, int fill, int border, int color) {
        FontRenderer font = this.screen.font();
        return x + StrataTheme.pillWidth(font, text) > this.left + this.width
                ? x
                : x + StrataTheme.drawPill(font, text, x, y, fill, border, color) + 5;
    }

    private int drawAccentPill(String text, int x, int y, int accent) {
        FontRenderer font = this.screen.font();
        return x + StrataTheme.pillWidth(font, text) > this.left + this.width
                ? x
                : x + StrataTheme.drawAccentPill(font, text, x, y, accent) + 5;
    }

    private void drawText(int mouseX, int mouseY, float partialTicks) {
        if (this.descriptionBottom > this.descriptionTop + 12) {
            StrataTheme.drawPanel(this.left, this.descriptionTop, this.left + this.width, this.descriptionBottom,
                    StrataTheme.SURFACE_INSET, StrataTheme.BORDER_SUBTLE);
            this.description.drawScreen(mouseX, mouseY, partialTicks);
        }
        if (this.meta.isEmpty()) {
            return;
        }
        StrataTheme.drawPanel(this.left, this.metaTop, this.left + this.width, this.bottom - 8,
                StrataTheme.SURFACE_CARD, StrataTheme.BORDER_SUBTLE);
        int columns = this.metaColumns();
        int gap = 12;
        int columnWidth = (this.width - 16 - gap * (columns - 1)) / columns;
        for (int i = 0; i < this.meta.size(); i++) {
            int x = this.left + 8 + i % columns * (columnWidth + gap);
            int y = this.metaTop + 6 - TEXT_OFFSET + i / columns * META_ROW_HEIGHT;
            this.meta.get(i).drawEntry(i, x, y, columnWidth, META_ROW_HEIGHT, mouseX, mouseY, true, partialTicks);
        }
    }

    private boolean hasStar() {
        return !this.screen.showsLayers() && this.mod.type() != ModEntry.Type.CHILD;
    }

    private int starLeft() {
        return this.left + this.width - STAR_SIZE;
    }

    private boolean isOverStar(int mouseX, int mouseY) {
        return UiDraw.isMouseWithin(this.starLeft(), this.nameTop - 1, STAR_SIZE, STAR_SIZE, mouseX, mouseY);
    }

    private boolean isOverUpdate(int mouseX, int mouseY) {
        return this.updateLeft >= 0
                && UiDraw.isMouseWithin(this.updateLeft, this.updateTop, UPDATE_SIZE, UPDATE_SIZE, mouseX, mouseY);
    }

}
