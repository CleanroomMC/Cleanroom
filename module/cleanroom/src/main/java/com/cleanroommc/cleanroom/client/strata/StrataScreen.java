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
import com.cleanroommc.cleanroom.client.strata.StrataButton.Style;
import com.cleanroommc.cleanroom.client.ui.DropdownMenu;
import com.cleanroommc.cleanroom.client.ui.DropdownMenuHandler;
import com.cleanroommc.cleanroom.client.ui.UiButton;
import com.cleanroommc.cleanroom.client.ui.UiDraw;
import com.cleanroommc.cleanroom.client.ui.UiTextField;
import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiYesNo;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.I18n;
import net.minecraft.init.Blocks;
import net.minecraft.init.SoundEvents;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.event.ClickEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Lists the installed mods under {@link Tab#MODS}, and orders and toggles strata packs, resource packs and mods under
 * {@link Tab#STRATA}.
 */
public class StrataScreen extends GuiScreen implements DropdownMenuHandler {

    // Mirrors the icon-only folder button on the other side of the header
    private static final int EMBLEM_LEFT = 13;
    private static final int CONFIRM_ENABLE_PACK = 0;

    private final @Nullable GuiScreen parent;
    private final StrataModsView mods = new StrataModsView(this);
    private final StrataLayersView layers = new StrataLayersView(this);
    private final StrataDetailsPane details = new StrataDetailsPane(this);
    private final Map<Tab, StrataButton> tabButtons = new EnumMap<>(Tab.class);

    private Tab activeTab;
    private boolean loaded;
    private boolean saveFailed;
    private boolean folderOpened;
    private boolean leftWindow;
    private @Nullable LayerRow pendingConfirm;
    private @Nullable DropdownMenu menu;
    private @Nullable List<String> tooltip;
    private int tooltipOffset;
    private int headerHeight;
    private int footerTop;
    private int listPaneWidth;
    private SearchField searchField;
    private StrataButton folderButton;
    private StrataButton optionsButton;
    private StrataButton doneButton;
    private StrataButton discardButton;
    private StrataButton applyButton;

    public StrataScreen(@Nullable GuiScreen parent, Tab initialTab) {
        this.parent = parent;
        this.activeTab = initialTab;
    }

    static <T> @Nullable T stepIn(List<T> items, @Nullable T current, int direction) {
        if (items.isEmpty()) {
            return null;
        }
        int index = current == null ? (direction > 0 ? 0 : items.size() - 1) : items.indexOf(current) + direction;
        return items.get(MathHelper.clamp(index, 0, items.size() - 1));
    }

    @Override
    public void setMenu(@Nullable DropdownMenu menu) {
        if (this.menu != null && this.menu != menu) {
            this.menu.hide();
        }
        this.menu = menu;
    }

    @Override
    public void initGui() {
        if (!this.loaded) {
            this.layers.load();
            this.loaded = true;
        }
        Keyboard.enableRepeatEvents(true);
        this.buttonList.clear();
        this.setMenu(null);

        boolean compact = this.height < 280 || this.width < 500;
        this.headerHeight = compact ? 30 : 34;
        int footerHeight = compact ? 28 : 32;
        this.footerTop = this.height - footerHeight;
        this.listPaneWidth = MathHelper.clamp((int) (this.width * 0.37F), 156, 290);

        this.initHeader();
        this.initLeftPane();
        this.details.init(this.listPaneWidth + 1, this.headerHeight, this.width, this.footerTop, compact);
        this.initFooter(this.footerTop + (footerHeight - 20) / 2);

        this.refreshList();
        this.refreshDetails();
        this.updateLayerControls();
        this.view().scrollToSelection();
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
        ModCatalog.saveFavourites();
        this.layers.cancelDrag();
        this.layers.releaseTextures();
        ModCatalog.releaseBackground();
    }

    @Override
    public void updateScreen() {
        this.searchField.updateCursorCounter();
        this.onWindowFocus(Display.isActive());
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        this.tooltip = null;
        this.tooltipOffset = 0;
        this.layers.updateDrag(mouseX, mouseY);
        this.drawDefaultBackground();

        // An open menu takes the mouse
        int x = this.menu == null ? mouseX : -1000;
        int y = this.menu == null ? mouseY : -1000;
        this.drawLeftPane(x, y, partialTicks);
        this.details.draw(x, y, partialTicks);
        this.drawHeader(x, y);
        this.drawFooter();
        super.drawScreen(x, y, partialTicks);

        if (this.menu != null) {
            drawRect(0, 0, this.width, this.height, 0x55000000);
            this.menu.drawScreen(this.mc, mouseX, mouseY);
        } else {
            this.drawButtonTooltips();
        }
        if (this.tooltip != null) {
            this.drawHoveringText(this.tooltip, mouseX, mouseY + this.tooltipOffset);
        }
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    public void handleMouseInput() throws IOException {
        super.handleMouseInput();
        if (this.menu == null) {
            this.view().list.handleMouseInput();
            this.details.description().handleMouseInput();
        }
    }

    @Override
    public void confirmClicked(boolean result, int id) {
        if (id != CONFIRM_ENABLE_PACK) {
            super.confirmClicked(result, id);
            return;
        }
        LayerRow row = this.pendingConfirm;
        this.pendingConfirm = null;
        this.mc.displayGuiScreen(this);
        if (result && row != null) {
            this.layers.enable(row);
        }
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) throws IOException {
        if (this.menu != null) {
            if (!this.menu.mousePressed(this.mc, mouseX, mouseY)) {
                this.setMenu(null);
            }
            return;
        }
        if (this.view().list.mouseClicked(mouseX, mouseY, button)
                || button == 0 && this.details.click(mouseX, mouseY)) {
            return;
        }
        this.searchField.mouseClicked(mouseX, mouseY, button);
        if (button == 1
                && UiDraw.isMouseWithin(this.searchField.x, this.searchField.y, this.searchField.width,
                        this.searchField.height, mouseX, mouseY)) {
            this.searchField.setText("");
            return;
        }
        super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void mouseReleased(int mouseX, int mouseY, int button) {
        this.layers.dropDragged();
        this.view().list.mouseReleased(mouseX, mouseY, button);
        super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    protected void keyTyped(char typedChar, int key) {
        if (key == Keyboard.KEY_ESCAPE) {
            if (this.menu != null) {
                this.setMenu(null);
            } else if (this.layers.changedBands() > 0) {
                this.mc.displayGuiScreen(new StrataUnsavedPrompt(this));
            } else {
                this.leave();
            }
            return;
        }
        if (!this.searchField.isFocused()) {
            if (key == Keyboard.KEY_F && isCtrlKeyDown() && !isShiftKeyDown() && !isAltKeyDown()) {
                this.searchField.setFocused(true);
                return;
            }
            if (key == Keyboard.KEY_UP || key == Keyboard.KEY_DOWN) {
                int direction = key == Keyboard.KEY_UP ? -1 : 1;
                if (this.showsLayers() && isShiftKeyDown()) {
                    this.layers.moveSelected(direction);
                } else {
                    this.view().step(direction);
                }
                return;
            }
        }
        this.searchField.textboxKeyTyped(typedChar, key);
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button instanceof UiButton uiButton) {
            uiButton.onClick();
        }
    }

    void rescan() {
        this.folderOpened = false;
        this.leftWindow = false;
        this.layers.load();
        this.layersChanged();
    }

    /**
     * Enables a disabled row, and asks first when it was made for another version.
     */
    void requestEnable(LayerRow row) {
        if (row.compatible()) {
            this.layers.enable(row);
            return;
        }
        this.pendingConfirm = row;
        this.mc.displayGuiScreen(new GuiYesNo(this, I18n.format("resourcePack.incompatible.confirm.title"),
                I18n.format("resourcePack.incompatible.confirm."
                                + (row.format > LayerRow.COMPATIBLE_FORMAT ? "new" : "old")),
                CONFIRM_ENABLE_PACK));
    }

    /**
     * Saves the layer edits and reloads what they touch.
     *
     * @return false when they couldn't be saved, and stay unsaved
     */
    boolean apply() {
        this.saveFailed = !this.layers.apply();
        return !this.saveFailed;
    }

    /**
     * Goes back to the screen this one was opened from.
     */
    void leave() {
        this.mc.displayGuiScreen(this.parent);
    }

    void showLayer(LayerRow row) {
        row.band.kind.filter.setValue(true);
        this.layers.select(row);
        this.switchTab(Tab.STRATA);
        this.layers.scrollToSelection();
    }

    void search(String query) {
        this.searchField.setText(query);
    }

    void refreshList() {
        this.view().refresh();
        String typed = this.searchField.getText();
        this.searchField.setSuggestion(typed.isEmpty()
                        ? I18n.format("cleanroom.gui.search") + "..."
                        : this.view().suggest(typed));
    }

    void refreshDetails() {
        LayerRow row = this.showsLayers() ? this.layers.selected() : null;
        ModEntry mod = this.showsLayers() ? (row == null ? null : row.mod) : this.mods.selected();
        this.details.show(mod, mod == null ? row : this.layers.rowOf(mod));
    }

    /**
     * Shows a change to the rows or their order.
     */
    void layersChanged() {
        this.saveFailed = false;
        this.refreshList();
        this.refreshDetails();
        this.updateLayerControls();
    }

    void openFolder(Kind kind) {
        Path dir = switch (kind) {
            case RESOURCE_PACKS -> this.mc.getResourcePackRepository().getDirResourcepacks().toPath();
            case STRATA_PACKS -> StratumProviders.strataPacksDir();
            case MODS -> CleanroomEnvironment.modsDirectory();
        };
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            CleanroomLog.strata().warn("Couldn't create {}: {}", dir, e.toString());
        }
        // Mods only change with a restart
        this.folderOpened = kind != Kind.MODS;
        this.leftWindow = false;
        OpenGlHelper.openFile(dir.toFile());
    }

    void openLink(@Nullable String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        this.handleComponentClick(new TextComponentString("").setStyle(
                new net.minecraft.util.text.Style().setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))));
    }

    void playClick() {
        this.mc.getSoundHandler().playSound(PositionedSoundRecord.getMasterRecord(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    boolean showsLayers() {
        return this.activeTab == Tab.STRATA;
    }

    int accent() {
        return this.activeTab.accent;
    }

    StrataModsView mods() {
        return this.mods;
    }

    StrataLayersView layers() {
        return this.layers;
    }

    FontRenderer font() {
        return this.fontRenderer;
    }

    <T extends GuiButton> T add(T button) {
        return this.addButton(button);
    }

    void setTooltip(String text) {
        this.tooltip = this.fontRenderer.listFormattedStringToWidth(text, 210);
    }

    /**
     * Shortens text that is wider than {@code maxWidth}, and ends it with three dots.
     */
    String trim(String text, int maxWidth) {
        return this.fontRenderer.getStringWidth(text) <= maxWidth
                ? text
                : this.fontRenderer
                                .trimStringToWidth(text, Math.max(0,
                                                maxWidth - this.fontRenderer.getStringWidth("...")))
                                .trim()
                        + "...";
    }

    /**
     * Shortens text to fit and shows the full text on hover.
     */
    void drawTrimmed(String text, int x, int y, int maxWidth, int color, int mouseX, int mouseY) {
        String shown = this.trim(text, maxWidth);
        this.fontRenderer.drawString(shown, x, y, color);
        if (!shown.equals(text)
                && UiDraw.isMouseWithin(x, y, maxWidth, this.fontRenderer.FONT_HEIGHT, mouseX, mouseY)) {
            this.setTooltip(text);
        }
    }

    /**
     * Draws text at twice its size.
     */
    void drawHeading(String text, int x, int y, int maxWidth) {
        GlStateManager.pushMatrix();
        GlStateManager.translate(x, y, 0.0F);
        GlStateManager.scale(2.0F, 2.0F, 2.0F);
        this.fontRenderer.drawStringWithShadow(this.trim(text, Math.max(12, maxWidth / 2)), 0, 0,
                StrataTheme.TEXT_PRIMARY);
        GlStateManager.popMatrix();
    }

    void drawPackIcon(LayerRow row, int x, int y, int size, float brightness) {
        TextureManager textures = this.mc.getTextureManager();
        if (row.icon == null) {
            textures.bindTexture(PackIcon.UNKNOWN);
        } else {
            row.icon.accept(textures);
        }
        GlStateManager.color(brightness, brightness, brightness, 1.0F);
        drawModalRectWithCustomSizedTexture(x, y, 0.0F, 0.0F, size, size, size, size);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    void drawModIcon(ModEntry mod, int x, int y, int size) {
        ModCatalog.loadIcon(mod);
        ImageInfo icon = mod.iconImage;
        if (icon != null) {
            this.mc.getTextureManager().bindTexture(icon.resource());
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            UiDraw.enableAlphaBlend();
            drawScaledCustomSizeModalRect(x, y, 0.0F, 0.0F, icon.width(), icon.height(), size, size, icon.width(),
                    icon.height());
            UiDraw.disableAlphaBlend();
            return;
        }
        if (mod.itemStack == null) {
            mod.itemStack = new ItemStack(Blocks.GRASS);
        }
        GlStateManager.enableDepth();
        GlStateManager.enableRescaleNormal();
        RenderHelper.enableGUIStandardItemLighting();
        float itemZ = this.itemRender.zLevel;
        this.itemRender.zLevel = 300.0F;
        try {
            this.itemRender.renderItemAndEffectIntoGUI(mod.itemStack, x + (size - 16) / 2, y + (size - 16) / 2);
        } catch (Exception e) {
            CleanroomLog.strata().error("Failed to draw icon '{}' for mod '{}'", mod.itemStack, mod.id(), e);
            mod.itemStack = new ItemStack(Blocks.GRASS);
        }
        this.itemRender.zLevel = itemZ;
        RenderHelper.disableStandardItemLighting();
        GlStateManager.disableRescaleNormal();
        GlStateManager.disableDepth();
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    /**
     * Reads the packs again once the player comes back from a folder this screen opened.
     */
    private void onWindowFocus(boolean focused) {
        if (!this.folderOpened) {
            return;
        }
        if (!focused) {
            this.leftWindow = true;
        } else if (this.leftWindow) {
            this.rescan();
        }
    }

    private void initHeader() {
        boolean labelled = this.width >= 540;
        int folderWidth = labelled ? 84 : 22;
        int folderLeft = this.width - 8 - folderWidth;
        this.folderButton = this.addButton(new StrataButton(folderLeft, (this.headerHeight - 20) / 2, folderWidth, 20,
                labelled ? I18n.format("cleanroom.packs.open_folder") : "", _ -> this.openActiveFolder()).spriteIcon(0,
                0));

        int gap = 2;
        int areaLeft = EMBLEM_LEFT + 18;
        int areaRight = folderLeft - 8;
        int tabWidth = MathHelper.clamp((areaRight - areaLeft - gap) / 2, 56, 130);
        int tabsWidth = tabWidth * 2 + gap;
        int x = MathHelper.clamp((this.width - tabsWidth) / 2, areaLeft, Math.max(areaLeft, areaRight - tabsWidth));
        for (Tab tab : Tab.values()) {
            this.tabButtons.put(tab, this.addButton(new StrataButton(x, 0, tabWidth, this.headerHeight - 1, tab.label(),
                                    _ -> this.switchTab(tab))
                                    .style(Style.TAB)
                                    .accent(tab.accent)));
            x += tabWidth + gap;
        }
    }

    private void initLeftPane() {
        int top = this.headerHeight + 6;
        this.optionsButton = this.addButton(new StrataButton(this.listPaneWidth - 26, top, 18, 18, "",
                button -> this.view().optionsMenu().toggle(button)).spriteIcon(40, 0));
        this.searchField = new SearchField(8, top, this.listPaneWidth - 38, 18);
        this.searchField.setMaxStringLength(128);
        this.searchField.setText(this.view().query);
        this.searchField.setResponder(text -> {
            this.view().query = text;
            this.refreshList();
        });

        int listTop = this.headerHeight + 30;
        int listHeight = this.footerTop - 4 - listTop;
        this.mods.init(6, listTop, this.listPaneWidth - 12, listHeight);
        this.layers.init(6, listTop, this.listPaneWidth - 12, listHeight);
    }

    private void initFooter(int top) {
        this.doneButton = this.addButton(new StrataButton(this.width - 74, top, 64, 20, I18n.format("gui.done"),
                _ -> this.leave()));
        this.applyButton = this.addButton(new StrataButton(this.doneButton.x - 108, top, 102, 20,
                        I18n.format("cleanroom.strata.apply_reload"),
                        _ -> this.applyAndReload())
                        .style(Style.PRIMARY)
                        .accent(StrataTheme.APPLY_GREEN));
        this.discardButton = this.addButton(new StrataButton(this.applyButton.x - 64, top, 58, 20,
                I18n.format("cleanroom.strata.discard"), _ -> this.layers.discard()).style(Style.DANGER));
    }

    private void drawHeader(int mouseX, int mouseY) {
        drawRect(0, 0, this.width, this.headerHeight, StrataTheme.SURFACE_BAR);
        drawRect(0, this.headerHeight - 1, this.width, this.headerHeight, StrataTheme.BORDER_SUBTLE);
        StrataTheme.drawStrataEmblem(EMBLEM_LEFT, (this.headerHeight - 12) / 2, 12, false);

        StrataButton tab = this.tabButtons.get(Tab.MODS);
        if (UiDraw.isMouseWithin(tab.x, tab.y, tab.width, tab.height, mouseX, mouseY)) {
            this.tooltip = List.of(I18n.format("cleanroom.gui.mod_count", ModCatalog.totalMods()), I18n.format(
                            "cleanroom.gui.library_count", ModCatalog.totalLibraries()));
            this.tooltipOffset = 10;
        }
    }

    private void drawLeftPane(int mouseX, int mouseY, float partialTicks) {
        drawRect(0, this.headerHeight, this.listPaneWidth, this.footerTop, StrataTheme.SURFACE_PANE);
        drawRect(this.listPaneWidth, this.headerHeight, this.listPaneWidth + 1, this.footerTop,
                StrataTheme.BORDER_SUBTLE);
        this.searchField.drawTextBox();
        if (this.searchField.isAdvanced()) {
            int x = this.searchField.x + this.searchField.width - 14;
            int y = this.searchField.y + (this.searchField.height - 10) / 2;
            this.mc.getTextureManager().bindTexture(StrataTheme.ICONS);
            UiDraw.enableAlphaBlend();
            drawModalRectWithCustomSizedTexture(x, y, 20, 10, 10, 10, 64, 64);
            UiDraw.disableAlphaBlend();
            if (UiDraw.isMouseWithin(x, y, 10, 10, mouseX, mouseY)) {
                this.setTooltip(I18n.format("cleanroom.gui.advanced_search.info"));
            }
        }
        if (this.showsLayers()) {
            this.layers.draw(mouseX, mouseY, partialTicks);
        } else {
            this.mods.list.drawScreen(mouseX, mouseY, partialTicks);
        }
    }

    private void drawFooter() {
        drawRect(0, this.footerTop, this.width, this.height, StrataTheme.SURFACE_BAR);
        drawRect(0, this.footerTop, this.width, this.footerTop + 1, StrataTheme.BORDER_SUBTLE);
        int changed = this.layers.changedBands();
        if (changed == 0) {
            return;
        }
        int centerY = (this.footerTop + this.height) / 2;
        drawRect(10, centerY - 2, 14, centerY + 2, this.saveFailed ? StrataTheme.DANGER : StrataTheme.APPLY_GREEN);
        String text = this.saveFailed
                ? I18n.format("cleanroom.strata.save_failed")
                : I18n.format(changed == 1 ? "cleanroom.strata.dirty_one" : "cleanroom.strata.dirty_many", changed);
        this.fontRenderer.drawStringWithShadow(this.fontRenderer.trimStringToWidth(text, Math.max(40,
                                this.discardButton.x - 26)),
                19, centerY - 4, this.saveFailed ? StrataTheme.DANGER : StrataTheme.TEXT_SECONDARY);
    }

    private void drawButtonTooltips() {
        if (this.folderButton.isMouseOver() && this.folderButton.displayString.isEmpty()) {
            this.setTooltip(I18n.format("cleanroom.packs.open_folder"));
        } else if (this.optionsButton.isMouseOver()) {
            this.setTooltip(I18n.format("cleanroom.gui.options"));
            this.tooltipOffset = 10;
        } else {
            this.details.drawTooltips();
        }
    }

    private void applyAndReload() {
        if (this.apply()) {
            this.initGui();
        }
    }

    private void switchTab(Tab next) {
        this.activeTab = next;
        this.setMenu(null);
        this.layers.cancelDrag();
        // The responder refreshes the list, but only when the text differs
        this.searchField.setText(this.view().query);
        this.refreshList();
        this.refreshDetails();
        this.updateLayerControls();
    }

    private void updateLayerControls() {
        int enabled = 0;
        int total = 0;
        for (LayerBand band : this.layers.bands()) {
            enabled += band.enabled.size();
            total += band.size();
        }
        this.tabButtons.get(Tab.MODS).badge(String.valueOf(ModCatalog.totalMods() + ModCatalog.totalLibraries()));
        this.tabButtons.get(Tab.STRATA).badge(enabled + "/" + total);
        this.tabButtons.forEach((tab, button) -> button.active(tab == this.activeTab));
        this.folderButton.accent(this.accent());
        this.optionsButton.accent(this.accent());

        boolean changed = this.layers.changedBands() > 0;
        this.doneButton.visible = !changed;
        this.applyButton.visible = changed;
        this.discardButton.visible = changed;
    }

    private void openActiveFolder() {
        LayerRow row = this.layers.selected();
        this.openFolder(!this.showsLayers() ? Kind.MODS : row == null ? Kind.STRATA_PACKS : row.band.kind);
    }

    private StrataView<?> view() {
        return this.showsLayers() ? this.layers : this.mods;
    }

    public enum Tab {

        MODS("mods", StrataTheme.ACCENT_MODS),
        STRATA("strata", StrataTheme.ACCENT_STRATA);

        private final String key;
        private final int accent;

        Tab(String key, int accent) {
            this.key = key;
            this.accent = accent;
        }

        String label() {
            return I18n.format("cleanroom.strata.tab." + this.key);
        }

    }

    /**
     * The search box over the list. A query that starts with {@code @} is an advanced one, on the Mods tab.
     */
    private final class SearchField extends UiTextField {

        SearchField(int x, int y, int width, int height) {
            super(StrataScreen.this.fontRenderer, x, y, width, height);
            this.setEnableBackgroundDrawing(false);
            this.setFormatter((text, pos) -> StrataScreen.this.showsLayers()
                    ? text
                    : ModCatalog.formatQuery(this.getText(), text, pos));
        }

        @Override
        public void drawTextBox() {
            StrataTheme.drawPanel(this.x, this.y, this.x + this.width, this.y + this.height, 0xFF000000,
                    this.isFocused() ? StrataScreen.this.accent() : StrataTheme.TEXT_MUTED);
            int left = this.x;
            int top = this.y;
            int fullWidth = this.width;
            this.x = left + 5;
            this.y = top + (this.height - StrataScreen.this.fontRenderer.FONT_HEIGHT) / 2 + 1;
            this.width = Math.max(0, fullWidth - (this.isAdvanced() ? 22 : 10));
            super.drawTextBox();
            this.x = left;
            this.y = top;
            this.width = fullWidth;
        }

        @Override
        public int getWidth() {
            return Math.max(0, this.width - 6);
        }

        boolean isAdvanced() {
            return !StrataScreen.this.showsLayers() && this.getText().startsWith("@");
        }

    }

}
