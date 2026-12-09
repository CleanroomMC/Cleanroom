/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.profiler.client;

import com.cleanroommc.cleanroom.client.ui.UiButton;
import com.cleanroommc.cleanroom.client.ui.UiTextField;
import com.cleanroommc.cleanroom.profiler.ProfileReport;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Kind;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Row;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Section;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Spot;
import com.cleanroommc.cleanroom.profiler.ProfileReport.Target;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.enums.Enum2ObjMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * Shows a profile as sortable, searchable tables: mods, listeners, entity and block entity types, the slowest
 * positions and the slowest chunks. Clicking a position fills a teleport command.
 */
public final class ProfileScreen extends GuiScreen {

    private static final int ROW_HEIGHT = 11;
    private static final int TABLE_TOP = 80;
    private static final int MARGIN = 10;

    private static Tab tab = Tab.MODS;

    private final ProfileReport report;
    private final Enum2ObjMap<Tab, Table<?>> tables = new Enum2ObjMap<>(Tab.class);

    private String query = "";
    private UiTextField search;
    private UiButton outlineButton;

    ProfileScreen(ProfileReport report) {
        this.report = report;
        tables.put(Tab.MODS, mods());
        tables.put(Tab.LISTENERS, listeners());
        tables.put(Tab.TYPES, types());
        tables.put(Tab.SPOTS, spots());
        tables.put(Tab.CHUNKS, chunks());
        tables.put(Tab.SECTIONS, sections());
    }

    @Override
    public void initGui() {
        Keyboard.enableRepeatEvents(true);
        int tabWidth = Math.min(100, (width - MARGIN * 2 - (Tab.values().length - 1) * 2) / Tab.values().length);
        int x = MARGIN;
        for (Tab each : Tab.values()) {
            addButton(new UiButton(x, 32, tabWidth, 20, I18n.format(each.key()), _ -> {
                tab = each;
                updateButtons();
            }));
            x += tabWidth + 2;
        }
        search = new UiTextField(fontRenderer, MARGIN + 1, 56, 160, 18);
        search.setMaxStringLength(128);
        search.setHint(I18n.format("cleanroom.profile.search"));
        search.setText(query);
        search.setResponder(text -> {
            query = text.toLowerCase(Locale.ROOT);
            tables.forEach((_, table) -> table.refresh(query));
        });
        outlineButton = addButton(new UiButton(MARGIN, height - 26, 160, 20, "", _ -> {
            ProfilerClient.outline = !ProfilerClient.outline;
            updateButtons();
        }));
        addButton(new UiButton(width - MARGIN - 100, height - 26, 100, 20, I18n.format("gui.done"),
                _ -> mc.displayGuiScreen(null)));
        tables.forEach((_, table) -> table.refresh(query));
        updateButtons();
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        fontRenderer.drawStringWithShadow(I18n.format(report.target() == Target.SERVER
                                ? "cleanroom.profile.title.server"
                                : "cleanroom.profile.title.client"),
                MARGIN, 8, 0xFFFFFF);
        fontRenderer.drawStringWithShadow(report.headline(), MARGIN, 19, 0xA0A0A0);
        search.drawTextBox();
        String note = I18n.format(report.target() == Target.SERVER
                        ? "cleanroom.profile.note.server"
                        : "cleanroom.profile.note.client");
        fontRenderer.drawStringWithShadow(fontRenderer.trimStringToWidth(note, width - MARGIN * 2 - 175), MARGIN + 172,
                61, 0x808080);
        List<String> tooltip = tables.get(tab).draw(this, mouseX, mouseY);
        super.drawScreen(mouseX, mouseY, partialTicks);
        if (tooltip != null) {
            drawHoveringText(tooltip, mouseX, mouseY);
        }
    }

    @Override
    public void handleMouseInput() throws IOException {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            tables.get(tab).scroll(wheel > 0 ? -3 : 3, (tableBottom() - TABLE_TOP - ROW_HEIGHT) / ROW_HEIGHT);
        }
    }

    @Override
    public void updateScreen() {
        search.updateCursorCounter();
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button instanceof UiButton uiButton) {
            uiButton.onClick();
        }
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) throws IOException {
        search.mouseClicked(mouseX, mouseY, button);
        if (button == 0 && tables.get(tab).click(this, mouseX, mouseY)) {
            return;
        }
        super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void keyTyped(char typedChar, int key) throws IOException {
        if (!search.textboxKeyTyped(typedChar, key)) {
            super.keyTyped(typedChar, key);
        }
    }

    private String time(long nanos) {
        return ProfileReport.micros(report.per(nanos));
    }

    private Table<ModLine> mods() {
        Obj2ObjOrderedMap<String, ModLine> lines = Obj2ObjMap.linked();
        for (Row row : report.mods()) {
            ModLine line = lines.computeIfAbsent(row.owner(), _ -> new ModLine(row.name(), row.owner()));
            if (row.worker()) {
                line.worker += row.self();
            } else {
                line.server += row.self();
                line.calls += row.calls();
            }
            line.failures += row.failures();
        }
        boolean server = report.target() == Target.SERVER;
        long budget = Math.max(1, server ? report.ticks().mean() : report.frames().mean());
        return new Table<ModLine>(new ArrayList<>(lines.asMap().values()), line -> line.name + " " + line.id, null)
                .text("mod", 3, line -> line.name)
                .number(server ? "server" : "client", 1, line -> line.server, this::time)
                .number("share", 1, line -> line.server, nanos -> String.format(Locale.ROOT, "%.1f%%",
                                report.per(nanos) * 100.0 / budget))
                .number("worker", 1, line -> line.worker, this::time)
                .number("calls", 1, line -> line.calls, String::valueOf)
                .sortBy(1);
    }

    private Table<Row> listeners() {
        return new Table<>(report.listeners(), row -> row.name() + " " + row.owner() + " " + row.detail(), null)
                .text("listener", 4, Row::name)
                .text("mod", 1.5F, Row::owner)
                .text("event", 2,
                        row -> row.worker()
                                ? row.detail() + " " + I18n.format("cleanroom.profile.worker")
                                : row.detail())
                .number("time", 1, Row::total, this::time)
                .number("self", 1, Row::self, this::time)
                .number("max", 1, Row::max, ProfileReport::micros)
                .number("calls", 1, Row::calls, String::valueOf)
                .number("failures", 1, Row::failures, String::valueOf)
                .sortBy(3);
    }

    private Table<Row> types() {
        return new Table<>(report.types(), row -> row.name() + " " + row.detail(), null)
                .text("name", 3, Row::name)
                .text("kind", 1.5F,
                        row -> I18n.format("cleanroom.profile.kind." + row.kind().name().toLowerCase(Locale.ROOT)))
                .number("time", 1, Row::total, this::time)
                .number("self", 1, Row::self, this::time)
                .number("max", 1, Row::max, ProfileReport::micros)
                .number("count", 1, row -> report.per(row.calls()), String::valueOf)
                .sortBy(2);
    }

    private Table<Spot> spots() {
        return new Table<>(report.spots(), spot -> spot.name(), this::teleport)
                .text("name", 3, Spot::name)
                .text("kind", 1.5F,
                        spot -> I18n.format("cleanroom.profile.kind." + spot.kind().name().toLowerCase(Locale.ROOT)))
                .number("dimension", 1, Spot::dimension, String::valueOf)
                .text("position", 2, spot -> spot.x() + " " + spot.y() + " " + spot.z())
                .number("time", 1, Spot::total, this::time)
                .number("max", 1, Spot::max, ProfileReport::micros)
                .sortBy(4);
    }

    private Table<Spot> chunks() {
        return new Table<>(report.chunks(), spot -> spot.name(), this::teleport)
                .number("dimension", 1, Spot::dimension, String::valueOf)
                .text("chunk", 1.5F, spot -> spot.x() + " " + spot.z())
                .text("blocks", 2,
                        spot -> spot.x() * 16 + " " + spot.z() * 16 + " to " + (spot.x() * 16 + 15) + " "
                                + (spot.z() * 16 + 15))
                .number("time", 1, Spot::total, this::time)
                .text("slowest", 3, Spot::name)
                .sortBy(3);
    }

    private Table<Section> sections() {
        return new Table<>(report.sections(), Section::name, null)
                .text("section", 4, section -> "  ".repeat(section.depth()) + section.name())
                .number("time", 1, Section::total, this::time)
                .number("self", 1, Section::self, this::time)
                .number("max", 1, Section::max, ProfileReport::micros)
                .number("calls", 1, section -> report.per(section.calls()), String::valueOf)
                .sortBy(-1);
    }

    private void teleport(Spot spot) {
        if (mc.world == null || mc.world.provider.getDimension() != spot.dimension()) {
            return;
        }
        String command = spot.kind() == Kind.CHUNK
                ? "/tp @s " + (spot.x() * 16 + 8) + " ~ " + (spot.z() * 16 + 8)
                : "/tp @s " + spot.x() + " " + (spot.y() + 1) + " " + spot.z();
        mc.displayGuiScreen(new GuiChat(command));
    }

    private void updateButtons() {
        outlineButton.displayString = I18n.format(ProfilerClient.outline
                        ? "cleanroom.profile.outline.on"
                        : "cleanroom.profile.outline.off");
        int index = 0;
        for (GuiButton button : buttonList) {
            if (index < Tab.values().length) {
                button.enabled = Tab.values()[index] != tab;
            }
            index++;
        }
    }

    private int tableBottom() {
        return height - 32;
    }

    private enum Tab {

        MODS,
        LISTENERS,
        TYPES,
        SPOTS,
        CHUNKS,
        SECTIONS;

        String key() {
            return "cleanroom.profile.tab." + name().toLowerCase(Locale.ROOT);
        }

    }

    private static final class ModLine {

        final String name;
        final String id;

        long server;
        long worker;
        long calls;
        long failures;

        ModLine(String name, String id) {
            this.name = name;
            this.id = id;
        }

    }

    private record Column<T>(String key, float weight, boolean number, Function<T, String> text, Comparator<T> order)
    { }

    private static final class Table<T> {

        private final List<T> rows;
        private final Function<T, String> searched;
        private final @Nullable Consumer<T> click;
        private final List<Column<T>> columns = new ArrayList<>();

        private List<T> shown = List.of();
        private int sort;
        private boolean descending = true;
        private int scroll;

        Table(List<T> rows, Function<T, String> searched, @Nullable Consumer<T> click) {
            this.rows = rows;
            this.searched = searched;
            this.click = click;
        }

        private static void cell(ProfileScreen screen, String text, int left, int right, int y, boolean number,
                int color) {
            String trimmed = screen.fontRenderer.trimStringToWidth(text, right - left - 6);
            int x = number ? right - 4 - screen.fontRenderer.getStringWidth(trimmed) : left + 3;
            screen.fontRenderer.drawStringWithShadow(trimmed, x, y, color);
        }

        Table<T> text(String key, float weight, Function<T, String> text) {
            columns.add(new Column<>(key, weight, false, text, Comparator.comparing(text,
                            String.CASE_INSENSITIVE_ORDER)));
            return this;
        }

        Table<T> number(String key, float weight, ToLongFunction<T> value, Function<Long, String> format) {
            columns.add(new Column<>(key, weight, true, row -> format.apply(value.applyAsLong(row)),
                    Comparator.comparingLong(value)));
            return this;
        }

        Table<T> sortBy(int column) {
            sort = column;
            return this;
        }

        void refresh(String query) {
            var filtered = rows.stream()
                    .filter(row -> query.isEmpty() || searched.apply(row).toLowerCase(Locale.ROOT).contains(query));
            // A negative column keeps the rows in report order, which for sections is their tree
            if (sort >= 0) {
                Comparator<T> order = columns.get(sort).order;
                filtered = filtered.sorted(descending ? order.reversed() : order);
            }
            shown = filtered.toList();
            scroll = 0;
        }

        void scroll(int by, int visible) {
            scroll = MathHelper.clamp(scroll + by, 0, Math.max(0, shown.size() - visible));
        }

        /**
         * @return the tooltip for the hovered row
         */
        @Nullable
        List<String> draw(ProfileScreen screen, int mouseX, int mouseY) {
            int[] edges = edges(MARGIN, screen.width - MARGIN);
            int bottom = screen.tableBottom();
            drawRect(MARGIN, TABLE_TOP - 2, screen.width - MARGIN, bottom, 0x60000000);
            for (int index = 0; index < columns.size(); index++) {
                Column<T> column = columns.get(index);
                String title = I18n.format("cleanroom.profile.column." + column.key)
                        + (index == sort ? descending ? " ▼" : " ▲" : "");
                cell(screen, title, edges[index], edges[index + 1], TABLE_TOP, column.number,
                        index == sort ? 0xFFFF80 : 0xFFFFFF);
            }
            drawRect(MARGIN, TABLE_TOP + ROW_HEIGHT - 2, screen.width - MARGIN, TABLE_TOP + ROW_HEIGHT - 1, 0x80FFFFFF);
            if (shown.isEmpty()) {
                screen.drawCenteredString(screen.fontRenderer, I18n.format("cleanroom.profile.empty"), screen.width / 2,
                        TABLE_TOP + ROW_HEIGHT * 2, 0x808080);
                return null;
            }
            List<String> tooltip = null;
            int y = TABLE_TOP + ROW_HEIGHT;
            for (int index = scroll; index < shown.size() && y + ROW_HEIGHT <= bottom; index++,y += ROW_HEIGHT) {
                T row = shown.get(index);
                boolean hovered = mouseY >= y - 1
                        && mouseY < y + ROW_HEIGHT - 1
                        && mouseX >= MARGIN
                        && mouseX < screen.width - MARGIN;
                if (hovered) {
                    drawRect(MARGIN, y - 1, screen.width - MARGIN, y + ROW_HEIGHT - 1, 0x40FFFFFF);
                } else if ((index & 1) == 1) {
                    drawRect(MARGIN, y - 1, screen.width - MARGIN, y + ROW_HEIGHT - 1, 0x20FFFFFF);
                }
                List<String> cells = hovered ? new ArrayList<>(columns.size() + 1) : null;
                for (int column = 0; column < columns.size(); column++) {
                    Column<T> col = columns.get(column);
                    String text = col.text.apply(row);
                    if (cells != null) {
                        cells.add(I18n.format("cleanroom.profile.column." + col.key) + ": " + text);
                    }
                    cell(screen, text, edges[column], edges[column + 1], y, col.number, 0xE0E0E0);
                }
                if (cells != null) {
                    if (click != null) {
                        cells.add(I18n.format("cleanroom.profile.teleport"));
                    }
                    tooltip = cells;
                }
            }
            if (shown.size() > (bottom - TABLE_TOP - ROW_HEIGHT) / ROW_HEIGHT) {
                int visible = (bottom - TABLE_TOP - ROW_HEIGHT) / ROW_HEIGHT;
                int track = bottom - TABLE_TOP - ROW_HEIGHT;
                int thumb = Math.max(8, track * visible / shown.size());
                int top = TABLE_TOP + ROW_HEIGHT + (track - thumb) * scroll / Math.max(1, shown.size() - visible);
                drawRect(screen.width - MARGIN - 2, top, screen.width - MARGIN, top + thumb, 0xA0FFFFFF);
            }
            return tooltip;
        }

        boolean click(ProfileScreen screen, int mouseX, int mouseY) {
            if (mouseX < MARGIN
                    || mouseX >= screen.width - MARGIN
                    || mouseY < TABLE_TOP - 1
                    || mouseY >= screen.tableBottom()) {
                return false;
            }
            if (mouseY < TABLE_TOP + ROW_HEIGHT - 1) {
                int[] edges = edges(MARGIN, screen.width - MARGIN);
                for (int index = 0; index < columns.size(); index++) {
                    if (mouseX >= edges[index] && mouseX < edges[index + 1]) {
                        descending = index != sort ? columns.get(index).number : !descending;
                        sort = index;
                        refresh(screen.query);
                        return true;
                    }
                }
                return false;
            }
            int index = scroll + (mouseY - TABLE_TOP - ROW_HEIGHT + 1) / ROW_HEIGHT;
            if (click != null && index < shown.size()) {
                click.accept(shown.get(index));
                return true;
            }
            return false;
        }

        private int[] edges(int left, int right) {
            float weights = 0;
            for (Column<T> column : columns) {
                weights += column.weight;
            }
            int[] edges = new int[columns.size() + 1];
            edges[0] = left;
            float at = left;
            for (int index = 0; index < columns.size(); index++) {
                at += (right - left) * columns.get(index).weight / weights;
                edges[index + 1] = Math.round(at);
            }
            return edges;
        }

    }

}
